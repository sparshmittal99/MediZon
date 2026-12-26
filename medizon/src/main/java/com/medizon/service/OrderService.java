package com.medizon.service;

import com.medizon.domain.*;
import com.medizon.dto.CartSummary;
import com.medizon.dto.Offer;
import com.medizon.dto.PeriodFilter;
import com.medizon.payment.Gateway;
import com.medizon.payment.PaymentGateways;
import com.medizon.repository.MedicineRepository;
import com.medizon.repository.OrderRepository;
import com.medizon.repository.PrescriptionRepository;
import com.medizon.repository.StoreItemRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Orders. Each order comes from one store: at checkout every line goes to the nearest store delivering to the address
 * that has it in stock, so a cart can become several orders, placed and paid for together (they share a checkout
 * reference). The delivery fee is worked out on the whole cart and charged once. A promo is spread over the lines;
 * MediZon Money pays each order as far as it goes, and the chosen method pays the rest.
 */
@Service
@RequiredArgsConstructor
public class OrderService {

    private final EntityManager entityManager;

    private final OrderRepository orders;
    private final MedicineRepository medicines;
    private final StoreItemRepository storeItems;
    private final PrescriptionRepository prescriptions;
    private final CartService cartService;
    private final CatalogService catalog;
    private final NotificationService notifications;
    private final StaffAlerts staffAlerts;
    private final MedicationPlanService planService;
    private final InvoiceService invoiceService;
    private final DeliveryAreaService deliveryAreas;
    private final AddressService addressService;
    private final ApplicationEventPublisher events;
    private final PrescriptionService prescriptionService;
    private final CouponService coupons;
    private final WalletService wallet;
    private final OrderSettingsService orderSettings;
    private final PaymentGateways gateways;
    private final StockHoldService stockHolds;
    private final com.medizon.repository.StoreAreaRepository storeAreas;

    /** One order line: packs of a medicine and how many packs each person gets. */
    /** @param othersPatient who the "Others" share is for, when known (from a prescription) */
    private record Line(Long medicineId, int quantity, Map<Member, Integer> packs, String othersPatient) {
        Line(Long medicineId, int quantity, Map<Member, Integer> packs) { this(medicineId, quantity, packs, null); }
    }

    // ------------------------------------------------------------------ customer checkout

    /**
     * A cart checked as checkout would check it: something deliverable to {@code ship}, prescriptions covered (or how
     * the rest get one: {@code rxCheck}, with the prescriptions uploaded at checkout), promo valid.
     */
    public record Ready(Address ship, CartSummary cart, PrescriptionService.Coverage coverage, CouponService.Applied promo,
                        RxCheck rxCheck, List<Prescription> uploads) {}

    /** Published once orders are placed waiting for their prescription: a consultation is opened for "No prescription". */
    public record AwaitingPrescription(List<Long> orderIds, RxCheck rxCheck) {}

    /**
     * Checks the cart can be ordered to {@code addressId}, before anything is paid for, the same way placing it does.
     *
     * @throws BusinessException naming what stops it
     */
    @Transactional
    public Ready ready(User user, Long addressId, String couponCode) {
        if (user.isStaff()) throw new BusinessException("Staff accounts can't place orders.");
        if (addressId == null) throw new BusinessException("Choose a delivery address.");
        Address ship = addressService.get(addressId, user);
        CartSummary cart = cartService.summary(user, ship.getPincode(), couponCode);
        if (cart.isEmpty()) {
            throw new BusinessException(cartService.count(user) > 0 ? "Tick at least one item in your cart to check out." : "Your cart is empty.");
        }
        // Lines that can't be ordered right now (out of stock, too few packs, not sold here) stay in the cart; the
        // rest is ordered
        if (cart.getCheckoutCount() == 0) {
            throw new BusinessException("None of the items you selected can be delivered to this address right now.");
        }

        // The admin's minimum order value, on the medicines before any promo or delivery fee
        orderSettings.requireMinimum(cart.getSubtotal());

        // Each prescription medicine comes from the customer's approved prescriptions: the one written for its
        // patient first, several if one hasn't enough. The rest get one as the customer chose: uploaded now for the
        // pharmacist to approve, or a digital prescription from a pharmacist who talks to them.
        PrescriptionService.Coverage coverage = prescriptionService.cover(user, rxLines(cart));
        RxCheck rxCheck = null;
        List<Prescription> uploads = List.of();
        if (!coverage.isComplete()) {
            rxCheck = cartService.rxChoice(user)
                    .orElseThrow(() -> new BusinessException("Choose Upload prescription or No prescription."));
            if (rxCheck == RxCheck.UPLOAD) {
                uploads = prescriptionService.checkoutUploads(user);
                if (uploads.isEmpty()) throw new BusinessException("Upload your prescription to place the order.");
            }
        }

        CouponService.Applied promo = coupons.require(user, couponCode, cart.getSubtotal());
        for (CartItem i : cart.getOrderable()) {
            if (i.getMembers().isEmpty()) throw new BusinessException("Choose who " + i.getMedicine().getName() + " is for.");
        }
        return new Ready(ship, cart, coverage, promo, rxCheck, uploads);
    }

    /** What MediZon Money pays of {@code total} (as far as the balance goes, if it's used) and what's left to pay. */
    public record Due(BigDecimal wallet, BigDecimal rest) {}

    public Due due(User user, BigDecimal total, boolean useWallet) {
        BigDecimal fromWallet = useWallet ? wallet.balance(user).min(total).max(BigDecimal.ZERO) : BigDecimal.ZERO;
        return new Due(fromWallet, total.subtract(fromWallet));
    }

    /**
     * Places the cart as one order per store; returns them, the biggest first. {@code couponCode} may be null;
     * {@code paymentMethod} may be null when MediZon Money covers everything. Online methods are only placed once
     * paid (see {@link PaymentService}).
     */
    @Transactional
    public List<Order> checkout(User user, PaymentMethod paymentMethod, Long addressId, String couponCode, boolean useWallet) {
        return checkout(user, paymentMethod, addressId, couponCode, useWallet, OrderSettingsService.PaymentCharge.NONE, null, null, null);
    }

    /**
     * As above, with {@code charge} for the way it's paid added to the biggest order. Transactional itself: it's what
     * pay on delivery and all-MediZon-Money checkout call, and the overload below is reached through {@code this}, so
     * its own annotation doesn't apply. Without it each wallet spend and order saved on its own, and two checkouts at
     * once could both pass the balance check.
     */
    @Transactional
    public List<Order> checkout(User user, PaymentMethod paymentMethod, Long addressId, String couponCode, boolean useWallet,
                                OrderSettingsService.PaymentCharge charge) {
        return checkout(user, paymentMethod, addressId, couponCode, useWallet, charge, null, null, null);
    }

    /**
     * Places the cart, paid by payment {@code gatewayPaymentId} of {@code gateway}'s order {@code gatewayOrderId} when given.
     * {@code charge} (the way it's paid, GST included) goes on the biggest order, like the delivery fee, before
     * MediZon Money is spent, so the money covers it in turn.
     */
    @Transactional
    public List<Order> checkout(User user, PaymentMethod paymentMethod, Long addressId, String couponCode, boolean useWallet,
                                OrderSettingsService.PaymentCharge charge,
                                Gateway gateway, String gatewayOrderId, String gatewayPaymentId) {
        return checkout(user, paymentMethod, addressId, couponCode, useWallet, charge, gateway, gatewayOrderId, gatewayPaymentId, null);
    }

    /**
     * As above; {@code paidOnline}, for an order paid through a gateway, is what the gateway took: the orders must come
     * to exactly that once MediZon Money has paid its part, or nothing is placed (and the payment is refunded).
     */
    @Transactional
    public List<Order> checkout(User user, PaymentMethod paymentMethod, Long addressId, String couponCode, boolean useWallet,
                                OrderSettingsService.PaymentCharge charge,
                                Gateway gateway, String gatewayOrderId, String gatewayPaymentId, BigDecimal paidOnline) {
        // One checkout at a time per customer, deciding on fresh figures: two at once could both spend the same
        // MediZon Money, promo use or prescription packs
        wallet.lockCustomer(user);
        prescriptionService.reread(user);
        Ready ready = ready(user, addressId, couponCode);
        Address ship = ready.ship();
        CartSummary cart = ready.cart();
        PrescriptionService.Coverage coverage = ready.coverage();
        CouponService.Applied promo = ready.promo();
        BigDecimal balance = useWallet ? wallet.balance(user) : BigDecimal.ZERO;
        if (balance.compareTo(cart.getTotal()) < 0 && (paymentMethod == null || paymentMethod == PaymentMethod.WALLET)) {
            throw new BusinessException(balance.signum() > 0
                    ? "MediZon Money covers ₹" + balance + ". Choose how to pay the remaining ₹" + cart.getTotal().subtract(balance) + "."
                    : "Choose how you'd like to pay.");
        }

        List<Line> lines = new ArrayList<>();
        for (CartItem i : cart.getOrderable()) {
            lines.add(new Line(i.getMedicine().getId(), i.getQuantity(), i.getAllocation(), i.getOthersPatientName()));
        }

        List<Order> placed = createOrders(user, lines, paymentMethod == null ? PaymentMethod.UPI : paymentMethod,
                coverage, OrderSource.CUSTOMER, ship, promo);
        // Prescription medicines no approved prescription covered: the order waits for its prescription
        List<Long> awaiting = new ArrayList<>();
        if (ready.rxCheck() != null) {
            for (Order o : placed) {
                if (!hasUncoveredRx(o)) continue;
                o.setRxCheck(ready.rxCheck());
                o.setRxReview(RxReview.PENDING);
                o.getAwaitedPrescriptions().addAll(ready.uploads());
                awaiting.add(o.getId());
            }
            if (!awaiting.isEmpty()) prescriptionService.sendWithOrder(ready.uploads());     // now it's the pharmacist's
        }
        if (charge != null && !charge.isFree() && !placed.isEmpty()) {
            Order biggest = placed.get(0);              // createOrders puts the biggest first, with the delivery fee
            biggest.setPaymentFee(charge.amount());
            biggest.setPaymentFeeGstRate(charge.gstRate());
            biggest.setTotal(biggest.getTotal().add(charge.amount()));
        }
        if (useWallet) {
            for (Order o : placed) {
                BigDecimal used = wallet.spend(user, o.getTotal(), "Paid for order " + o.getOrderNumber(), o.getCustomerPath());
                o.setWalletUsed(used);
                if (used.signum() > 0 && used.compareTo(o.getTotal()) >= 0) {
                    o.setPaymentMethod(PaymentMethod.WALLET);
                    o.setPaymentStatus(PaymentStatus.PAID);
                }
            }
            BigDecimal paid = placed.stream().map(Order::getWalletUsed).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (paid.signum() > 0) {
                Order first = placed.get(0);
                notifications.notify(user, NotificationType.ORDER_UPDATE, "Paid with MediZon Money",
                        "₹" + paid + " paid with MediZon Money for " + (placed.size() == 1 ? "order " + first.getOrderNumber()
                                : "orders " + placed.stream().map(Order::getOrderNumber).collect(Collectors.joining(", ")))
                                + ". Balance left: ₹" + wallet.balance(user) + ".",
                        placed.size() == 1 ? first.getCustomerPath() : "/wallet");
            }
        }
        if (gatewayPaymentId != null && paidOnline != null) {
            // What's left after MediZon Money is what the gateway must have taken, to the paisa
            BigDecimal due = placed.stream().filter(o -> o.getPaymentMethod() != PaymentMethod.WALLET)
                    .map(o -> o.getTotal().subtract(o.getWalletUsed() == null ? BigDecimal.ZERO : o.getWalletUsed()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (due.compareTo(paidOnline) != 0) {
                throw new BusinessException("Your MediZon Money balance changed while you were paying: ₹" + due
                        + " was due online, not ₹" + paidOnline + ".");
            }
        }
        if (gatewayPaymentId != null) {
            for (Order o : placed) {
                if (o.getPaymentMethod() == PaymentMethod.WALLET) continue;   // all MediZon Money: nothing went through the gateway
                o.setPaymentGateway(gateway);
                o.setGatewayOrderId(gatewayOrderId);
                o.setGatewayPaymentId(gatewayPaymentId);
                o.setPaymentStatus(PaymentStatus.PAID);
            }
        }
        prescriptionService.finishUse(coverage.prescriptions());
        stockHolds.releaseFor(user.getId());                        // what was held for them is now sold to them
        Cart from = cartService.checkOut(user, cart.getOrderable());   // only what was ordered; the rest stays in the cart
        placed.forEach(o -> o.setCart(from));
        if (placed.size() == 1) {
            Order o = placed.get(0);
            notifications.notify(user, NotificationType.ORDER_UPDATE, "Order placed",
                    "Order " + o.getOrderNumber() + " for ₹" + o.getTotal() + " is placed.", o.getCustomerPath());
        } else {
            BigDecimal total = placed.stream().map(Order::getTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
            notifications.notify(user, NotificationType.ORDER_UPDATE, "Orders placed",
                    "Your cart of ₹" + total + " comes from " + placed.size() + " stores, so it's " + placed.size() + " orders: "
                            + placed.stream().map(o -> o.getOrderNumber() + " (" + o.getStore().getName() + ")").collect(Collectors.joining(", ")) + ".",
                    "/orders");
        }
        placed.forEach(this::alertStore);
        placed.forEach(o -> events.publishEvent(new OrderEmailService.Placed(o.getId())));
        if (!awaiting.isEmpty()) events.publishEvent(new AwaitingPrescription(awaiting, ready.rxCheck()));
        return placed;
    }

    /** A prescription medicine on it isn't (fully) taken from an approved prescription. */
    public static boolean hasUncoveredRx(Order o) {
        return o.getItems().stream().anyMatch(OrderService::uncoveredPacks);
    }

    /** A prescription medicine line with packs no prescription covers yet. */
    public static boolean uncoveredPacks(OrderItem i) {
        if (!i.getMedicine().isPrescriptionRequired()) return false;
        return i.getPrescriptionUses().stream().mapToInt(PrescriptionUse::getPacks).sum() < i.getQuantity();
    }

    /**
     * Who a line is for, for the invoice: each member's patient name. The "Others" share is the name it came with from
     * a prescription, else (for a prescription medicine) the patient on the prescription it used.
     */
    private static String patients(Line line, List<PrescriptionService.Take> takes) {
        String rxPatient = takes.isEmpty() ? null : takes.get(0).item().getPrescription().getPatientName();
        String names = line.packs().keySet().stream()
                .map(who -> !who.isOthers() ? who.getPatient()
                        : line.othersPatient() != null ? line.othersPatient() : rxPatient)
                .filter(n -> n != null && !n.isBlank()).distinct().collect(Collectors.joining(", "));
        return names.isEmpty() ? null : names.length() > 200 ? names.substring(0, 199) + "…" : names;
    }

    /** The cart's prescription medicines, with the packs and the patients each is for, to cover from prescriptions. */
    public static List<PrescriptionService.RxLine> rxLines(CartSummary cart) {
        List<PrescriptionService.RxLine> out = new ArrayList<>();
        for (CartItem i : cart.getOrderable()) {
            if (!i.getMedicine().isPrescriptionRequired()) continue;
            Set<String> patients = new LinkedHashSet<>();
            i.getAllocation().keySet().forEach(m -> {
                if (!m.isOthers()) {
                    if (m.getPatient() != null && !m.getPatient().isBlank()) patients.add(m.getPatient());
                } else if (i.getOthersPatientName() != null) {          // may name several people: "Priya Verma, Ravi Kumar"
                    for (String n : i.getOthersPatientName().split(",")) if (!n.isBlank()) patients.add(n.trim());
                }
            });
            out.add(new PrescriptionService.RxLine(i.getMedicine(), i.getQuantity(), patients));
        }
        return out;
    }

    private static Set<String> patientOf(Member m) {
        return m == null || m.getPatient() == null ? Set.of() : Set.of(m.getPatient());
    }

    private void alertStore(Order o) {
        staffAlerts.notifyStore(o.getStore(), false, NotificationType.ORDER_UPDATE,
                (o.isExchange() ? "Replacement to send: " : "New order ") + o.getOrderNumber(),
                o.getItemCount() + " pack(s)" + (o.isExchange() ? " for exchange " + o.getExchangeNumber() + ", already confirmed and free of charge."
                        : ", ₹" + o.getTotal() + (o.isAutoReorder() ? " (automatic refill)." : "."))
                        + (o.isAwaitingPrescription() ? " Its prescription is with the pharmacist; confirm it once approved." : ""),
                "/admin/orders/" + o.getId());
    }

    // ------------------------------------------------------------------ auto refill

    /** Why an auto-refill can't be placed right now, or empty if it can. Never throws. */
    /** Why an automatic refill can't be placed: the full reason for the alert, and a short status for the plan card. */
    public record ReorderBlocker(String reason, String status) {}

    public Optional<ReorderBlocker> autoReorderBlocker(MedicationPlan plan) {
        User user = plan.getUser();
        Medicine m = plan.getMedicine();
        Address ship = refillAddress(plan);
        if (ship == null) return blocked("there's no saved delivery address",
                "No delivery address. Add one to refill");
        if (!deliveryAreas.isServiceable(ship.getPincode())) return blocked("we don't deliver to PIN code " + ship.getPincode() + " yet",
                "We don't deliver to " + ship.getPincode() + " yet");
        if (!m.isActive()) return blocked(m.getName() + " is no longer sold on MediZon", "No longer sold on MediZon");
        Offer offer = catalog.offer(m, ship.getPincode(), Math.max(1, plan.getReorderPacks()));
        if (!offer.isListed()) return blocked(m.getName() + " isn't sold by the stores that deliver to " + ship.getPincode(),
                "Not sold by stores near " + ship.getPincode());
        if (!offer.canSell(Math.max(1, plan.getReorderPacks()))) return blocked(m.getName() + " is out of stock for delivery to " + ship.getPincode(),
                "Out of stock. We'll refill when it's back");
        if (m.isPrescriptionRequired() && !prescriptionService.cover(user, List.of(new PrescriptionService.RxLine(m,
                Math.max(1, plan.getReorderPacks()), patientOf(plan.getMember())))).isComplete()) {
            return blocked("there's no approved prescription with " + Math.max(1, plan.getReorderPacks()) + " pack(s) of "
                    + m.getName() + " left on it. Upload a new prescription",
                    "Rx medicine: upload a valid prescription to refill");
        }
        return Optional.empty();
    }

    private static Optional<ReorderBlocker> blocked(String reason, String status) {
        return Optional.of(new ReorderBlocker(reason, status));
    }

    @Transactional
    public Order placeAutoReorder(MedicationPlan plan) {
        User user = plan.getUser();
        Medicine m = plan.getMedicine();
        int packs = Math.max(1, plan.getReorderPacks());
        PrescriptionService.Coverage coverage = m.isPrescriptionRequired()
                ? prescriptionService.cover(user, List.of(new PrescriptionService.RxLine(m, packs, patientOf(plan.getMember()))))
                : PrescriptionService.Coverage.NONE;
        coverage.require();
        Map<Member, Integer> forWhom = plan.getMember() == null ? Map.of() : Map.of(plan.getMember(), packs);
        Order o = createOrders(user, List.of(new Line(m.getId(), packs, forWhom)),
                PaymentMethod.COD, coverage, OrderSource.AUTO_REORDER, refillAddress(plan), null).get(0);
        prescriptionService.finishUse(coverage.prescriptions());
        alertStore(o);
        events.publishEvent(new OrderEmailService.Placed(o.getId()));
        return o;
    }

    /** The address chosen on the reminder for automatic refills, else the default address. */
    private Address refillAddress(MedicationPlan plan) {
        return plan.getRefillAddress() != null ? plan.getRefillAddress()
                : addressService.defaultFor(plan.getUser()).orElse(null);
    }

    // ------------------------------------------------------------------ shared core

    /**
     * Places the lines as one order per store: each line goes to the nearest store delivering to {@code ship} that
     * has enough in stock. {@code ship} is the saved address to deliver to; without one, the account's address.
     */
    private List<Order> createOrders(User user, List<Line> lines, PaymentMethod paymentMethod,
                                     PrescriptionService.Coverage coverage, OrderSource source, Address ship,
                                     CouponService.Applied promo) {
        if (ship == null && !user.hasAddress()) throw new BusinessException("Add a delivery address first.");
        String pincode = ship != null ? ship.getPincode() : user.getPincode();
        deliveryAreas.requireServiceable(pincode);

        Map<Medicine, Integer> wanted = new LinkedHashMap<>();
        Map<Long, Medicine> byId = new HashMap<>();
        for (Line line : lines) {
            Medicine m = medicines.findById(line.medicineId())
                    .orElseThrow(() -> new BusinessException("A medicine in your order no longer exists."));
            if (!m.isActive()) throw new BusinessException(m.getName() + " is no longer sold.");
            // The cart already enforces this; checked again so a corrupt line can never make a negative order or stock
            if (line.quantity() <= 0 || line.quantity() > CartService.MAX_PACKS_PER_LINE) {
                throw new BusinessException("The quantity of " + m.getName() + " isn't valid. Change it in your cart and try again.");
            }
            wanted.merge(m, line.quantity(), Integer::sum);
            byId.put(m.getId(), m);
        }
        Map<Long, Offer> offers = catalog.offers(wanted, pincode, user);

        // The promo spread over the lines in cart order, as the cart showed it
        Map<Line, BigDecimal> lineDiscount = new IdentityHashMap<>();
        if (promo != null && promo.isOk()) {
            List<BigDecimal> shares = Discounts.split(promo.discount(), lines.stream()
                    .map(l -> offers.get(l.medicineId()).price().multiply(BigDecimal.valueOf(l.quantity()))).toList());
            for (int k = 0; k < lines.size(); k++) lineDiscount.put(lines.get(k), shares.get(k));
        }

        // Which store supplies each line, nearest first
        Map<Long, List<Line>> byStore = new LinkedHashMap<>();
        Map<Long, Store> stores = new HashMap<>();
        for (Line line : lines) {
            Offer o = offers.get(line.medicineId());
            Medicine m = byId.get(line.medicineId());
            if (!o.canSell(wanted.get(m))) {
                throw new BusinessException(!o.isListed() ? m.getName() + " isn't sold by the stores that deliver to " + pincode + "."
                        : o.stock() == 0 ? m.getName() + " is out of stock for delivery to " + pincode + "."
                        : "Only " + o.stock() + " packs of " + m.getName() + " are available for delivery to " + pincode + ".");
            }
            byStore.computeIfAbsent(o.store().getId(), k -> new ArrayList<>()).add(line);
            stores.put(o.store().getId(), o.store());
        }

        // Every stock row is locked up front, lowest id first, so two checkouts sharing medicines wait for each other
        // instead of deadlocking; stock held for others paying online right now can't be sold
        List<Long> itemIds = lines.stream().map(l -> offers.get(l.medicineId()).item().getId()).distinct().toList();
        Map<Long, StoreItem> locked = stockHolds.lock(itemIds);
        Map<Long, Integer> heldForOthers = stockHolds.heldByOthers(itemIds, user.getId());

        String ref = byStore.size() > 1 ? newCheckoutRef() : null;
        List<Order> placed = new ArrayList<>();
        for (Map.Entry<Long, List<Line>> group : byStore.entrySet()) {
            Order order = newOrder(user, paymentMethod, source, ship);
            order.setStore(stores.get(group.getKey()));
            order.setCheckoutRef(ref);
            BigDecimal subtotal = BigDecimal.ZERO;
            for (Line line : group.getValue()) {
                Offer offer = offers.get(line.medicineId());
                StoreItem si = locked.get(offer.item().getId());
                if (si == null) throw new BusinessException("A medicine in your order is no longer listed.");
                Medicine m = si.getMedicine();
                int qty = line.quantity();
                si.setHeld(heldForOthers.getOrDefault(si.getId(), 0));
                if (!si.isSellable() || si.getAvailable() < qty) {
                    throw new BusinessException(StockHoldService.shortBy(si, m.getName()));
                }
                si.setStock(si.getStock() - qty);

                OrderItem item = new OrderItem();
                item.setMedicine(m);
                item.setMedicineName(m.getName());
                item.setUnitPrice(si.getSellingPrice());
                item.setQuantity(qty);
                item.setLineTotal(si.getSellingPrice().multiply(BigDecimal.valueOf(qty)));
                item.setDiscount(lineDiscount.getOrDefault(line, BigDecimal.ZERO).min(item.getLineTotal()));
                item.setHsnCode(m.getHsnCode());
                item.setGstRate(m.getGstRate());
                item.setExpiryDate(si.getExpiryDate());
                item.setReturnableAtOrder(m.isReturnable());
                line.packs().forEach((who, n) -> {
                    item.getMembers().add(who);
                    item.getPacks().put(who.getId(), n);
                });
                List<PrescriptionService.Take> takes = m.isPrescriptionRequired() ? coverage.forMedicine(m.getId()) : List.of();
                PrescriptionService.use(item, takes);       // which prescription(s) it came from
                item.setPatientName(patients(line, takes));
                order.addItem(item);
                subtotal = subtotal.add(item.getLineTotal());
            }
            // The order's first prescription, for the Rx badge and older screens; each line names its own
            order.getPrescriptionsUsed().stream().findFirst().ifPresent(rx -> {
                order.setPrescription(rx);
                order.setDoctorName(rx.getDoctorName());
                order.setPrescriptionDate(rx.getPrescribedOn());
            });
            order.setSubtotal(subtotal);
            order.setDiscount(order.getItems().stream().map(OrderItem::getDiscount).reduce(BigDecimal.ZERO, BigDecimal::add));
            if (order.isDiscounted()) order.setCouponCode(promo.coupon().getCode());
            placed.add(order);
        }

        // One delivery fee for the whole cart, on the biggest order
        BigDecimal cartSubtotal = placed.stream().map(Order::getSubtotal).reduce(BigDecimal.ZERO, BigDecimal::add);
        placed.sort(Comparator.comparing(Order::getSubtotal).reversed());
        BigDecimal fee = orderSettings.deliveryFee(cartSubtotal);
        for (int k = 0; k < placed.size(); k++) {
            Order o = placed.get(k);
            o.setDeliveryFee(k == 0 ? fee : BigDecimal.ZERO);
            BigDecimal exact = o.getSubtotal().subtract(o.getDiscount()).add(o.getDeliveryFee());
            o.setRoundOff(RoundOff.of(exact));
            o.setTotal(exact.add(o.getRoundOff()));
        }
        return orders.saveAll(placed);
    }

    // ------------------------------------------------------------------ exchange replacements

    /**
     * The free replacement for an approved exchange: the same packs of the same medicines, from the store that sold
     * them, to the address the original went to. It starts confirmed (nothing to place or pay for) and then runs
     * like any order. Lines keep what was paid for them on the original, so a later return of a replacement refunds
     * that; the order itself totals nothing and gets no tax invoice.
     *
     * @throws BusinessException when the store hasn't enough packs left to send
     */
    @Transactional
    public Order createReplacement(ReturnRequest exchange) {
        Order original = exchange.getOrder();
        Store store = original.getStore();
        if (store == null) throw new BusinessException("The original order has no store to send a replacement from.");

        Order o = new Order();
        o.setOrderNumber(newOrderNumber());
        o.setUser(original.getUser());
        o.setStore(store);
        o.setSource(OrderSource.EXCHANGE);
        o.setStatus(OrderStatus.CONFIRMED);
        o.setExchangeFor(original);
        o.setExchangeNumber(exchange.getReturnNumber());
        // Same payment details as the original, so a later refund on a replacement goes back where the money came from
        o.setPaymentMethod(original.getPaymentMethod());
        o.setPaymentGateway(original.getPaymentGateway());
        o.setGatewayOrderId(original.getGatewayOrderId());
        o.setGatewayPaymentId(original.getGatewayPaymentId());
        o.setPaymentStatus(PaymentStatus.PAID);
        o.setShippingAddress(original.getShippingAddress());
        o.setContactPhone(original.getContactPhone());
        o.setShippingState(original.getShippingState());
        o.setShippingLatitude(original.getShippingLatitude());
        o.setShippingLongitude(original.getShippingLongitude());
        o.setReceiverName(original.getReceiverName());
        o.setAddressLabel(original.getAddressLabel());
        o.setBillingName(original.getBillingName());
        o.setBillingAddress(original.getBillingAddress());
        o.setBillingGstin(original.getBillingGstin());
        o.setPrescription(original.getPrescription());
        o.setDoctorName(original.getDoctorName());
        o.setPrescriptionDate(original.getPrescriptionDate());

        // The store's shelf row for each medicine, locked lowest id first like checkout, so the packs can't be sold twice
        Map<Long, Long> rowFor = new HashMap<>();   // medicine id -> store item id
        for (ReturnItem ri : exchange.getItems()) {
            Medicine m = ri.getOrderItem().getMedicine();
            StoreItem si = storeItems.findByStoreAndMedicine(store, m)
                    .orElseThrow(() -> new BusinessException(store.getName() + " no longer stocks " + m.getName()
                            + ", so it can't be exchanged. Reject the exchange so the customer can return it instead."));
            rowFor.put(m.getId(), si.getId());
        }
        List<Long> rowIds = rowFor.values().stream().distinct().sorted().toList();
        Map<Long, StoreItem> locked = stockHolds.lock(rowIds);
        Map<Long, Integer> heldForOthers = stockHolds.heldByOthers(rowIds, original.getUser().getId());
        for (ReturnItem ri : exchange.getItems()) {
            OrderItem was = ri.getOrderItem();
            StoreItem si = locked.get(rowFor.get(was.getMedicine().getId()));
            int qty = ri.getQuantity();
            si.setHeld(heldForOthers.getOrDefault(si.getId(), 0));
            if (si.getAvailable() < qty) {
                throw new BusinessException("Only " + Math.max(0, si.getAvailable()) + " pack(s) of " + was.getMedicineName()
                        + " are in stock at " + store.getName() + " for this exchange of " + qty
                        + ". Restock first, or reject the exchange so the customer can return it instead.");
            }
            si.setStock(si.getStock() - qty);
            events.publishEvent(new StockChanged(si.getMedicine().getId()));

            OrderItem item = new OrderItem();
            item.setMedicine(was.getMedicine());
            item.setMedicineName(was.getMedicineName());
            item.setUnitPrice(was.getUnitPrice());
            item.setQuantity(qty);
            BigDecimal promo = discountShare(was, qty);
            item.setDiscount(promo);
            item.setLineTotal(ReturnService.paidFor(was, qty).add(promo));
            item.setHsnCode(was.getHsnCode());
            item.setGstRate(was.getGstRate());
            item.setExpiryDate(si.getExpiryDate());
            item.setReturnableAtOrder(was.isReturnable());
            item.setPatientName(was.getPatientName());
            item.setPrescribedBy(was.getPrescribedBy());
            List<Member> who = was.getSortedMembers();
            int[] share = was.shareOf(who, qty);
            for (int k = 0; k < who.size(); k++) {
                item.getMembers().add(who.get(k));
                if (!was.getPacks().isEmpty()) item.getPacks().put(who.get(k).getId(), share[k]);
            }
            o.addItem(item);
        }
        o.setSubtotal(BigDecimal.ZERO);
        o.setDiscount(BigDecimal.ZERO);
        o.setDeliveryFee(BigDecimal.ZERO);
        o.setTotal(BigDecimal.ZERO);
        o.setExpectedBy(expectedBy(store, ReturnService.orderPincode(original)));
        orders.save(o);
        alertStore(o);
        return o;
    }

    /** This line's promo share for {@code qty} of its packs, rounded down like refunds are. */
    private static BigDecimal discountShare(OrderItem item, int qty) {
        BigDecimal d = item.getDiscount() == null ? BigDecimal.ZERO : item.getDiscount();
        if (qty >= item.getQuantity()) return d;
        return d.multiply(BigDecimal.valueOf(qty)).divide(BigDecimal.valueOf(item.getQuantity()), 2, java.math.RoundingMode.DOWN);
    }

    /** The last day the store's delivery time to {@code pincode} promises; three days out when it has none. */
    LocalDate expectedBy(Store store, String pincode) {
        Optional<StoreArea> area = pincode == null ? Optional.empty() : storeAreas.findByStoreAndPincode(store, pincode);
        return area.map(a -> DeliveryTimeService.estimate(a.getMinDays(), a.getMaxDays()).getTo())
                .orElse(LocalDate.now().plusDays(3));
    }

    private Order newOrder(User user, PaymentMethod paymentMethod, OrderSource source, Address ship) {
        Order order = new Order();
        order.setOrderNumber(newOrderNumber());
        order.setUser(user);
        order.setPaymentMethod(paymentMethod);
        order.setSource(source);
        if (ship != null) {
            order.setShippingAddress(ship.getFormatted());
            order.setContactPhone(ship.getReceiverPhone());
            order.setShippingState(ship.getState());
            order.setReceiverName(ship.getReceiverName());
            order.setAddressLabel(ship.getLabel());
            order.setShippingLatitude(ship.getLatitude());
            order.setShippingLongitude(ship.getLongitude());
        } else {
            order.setShippingAddress(user.getFormattedAddress());
            order.setContactPhone(user.getPhone());
            order.setShippingState(user.getState());
            order.setReceiverName(user.getFullName());
        }
        if (user.hasBillingAddress()) {
            order.setBillingName(user.getBilling().getName());
            order.setBillingAddress(user.getBilling().getFormatted());
            order.setBillingGstin(user.getBilling().getGstin());
        } else {
            order.setBillingName(user.getFullName());   // the buyer, even when the parcel goes to someone else
            order.setBillingAddress(order.getShippingAddress());
        }
        // Cash / UPI on delivery are paid at the door. Online orders are only placed once paid (PaymentService), or
        // simulated as paid when no gateway has keys.
        order.setPaymentStatus(paymentMethod.isOnDelivery() ? PaymentStatus.PENDING : PaymentStatus.PAID);
        return order;
    }

    private String newOrderNumber() {
        return "MZ" + LocalDate.now().format(DateTimeFormatter.ofPattern("yyMMdd"))
                + String.format("%05d", new Random().nextInt(100_000));
    }

    private String newCheckoutRef() {
        return "CK" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyMMddHHmmss"))
                + String.format("%04d", new Random().nextInt(10_000));
    }

    // ------------------------------------------------------------------ lifecycle

    @Transactional
    public Order updateStatus(Long orderId, OrderStatus next) {
        return updateStatus(orderId, next, o -> { });
    }

    /**
     * As above, with the caller's own changes ({@code changes}: a cancel reason, a rejected prescription) made to the
     * order once it's locked. Callers must not change the order before calling: those changes would be thrown away.
     */
    @Transactional
    public Order updateStatus(Long orderId, OrderStatus next, java.util.function.Consumer<Order> changes) {
        Order o = orders.findById(orderId).orElseThrow(() -> new NotFoundException("Order not found."));
        // Read it again under a row lock, without writing anything first: two cancellations at once (a double click, a
        // script, a pharmacist's rejection) would otherwise both see it open and both refund and restock. Writing a
        // caller's stale copy first could even undo a cancellation that committed meanwhile. The second one waits
        // here, then finds it cancelled.
        entityManager.refresh(o, LockModeType.PESSIMISTIC_WRITE);
        if (next == OrderStatus.CANCELLED) {
            // Its wallet refund and prescription packs belong to the customer: after them, as checkout does
            wallet.lockCustomer(o.getUser());
            prescriptionService.reread(o);
        }
        changes.accept(o);
        if (!o.getStatus().canMoveTo(next)) {
            throw new BusinessException("An order that is " + o.getStatus().getLabel().toLowerCase()
                    + " can't be marked " + next.getLabel().toLowerCase() + ".");
        }
        Refund refund = next == OrderStatus.CANCELLED && !o.isExchange() ? cancellationRefund(o) : Refund.NONE;
        BigDecimal onlineBack = refund.online();
        // Paid online: the money goes back through the gateway first, so a refund that fails leaves the order as it was
        if (onlineBack.signum() > 0) {
            o.setGatewayRefundId(gateways.get(o.getPaymentGateway()).refund(o.getGatewayOrderId(), o.getGatewayPaymentId(),
                    onlineBack.movePointRight(2).longValueExact(),
                    "Order " + o.getOrderNumber() + " cancelled"));
        }
        o.setStatus(next);
        o.setUpdatedAt(LocalDateTime.now());

        // A replacement has no invoice of its own: the sale was invoiced on the original order
        if ((next == OrderStatus.SHIPPED || next == OrderStatus.OUT_FOR_DELIVERY) && !o.isExchange()) invoiceService.issue(o);
        if (next == OrderStatus.DELIVERED) {
            if (!o.isExchange()) invoiceService.issue(o);   // no-op unless it skipped "shipped" before invoices existed
            o.setDeliveredAt(LocalDateTime.now());
            if (o.getPaymentStatus() == PaymentStatus.PENDING) o.setPaymentStatus(PaymentStatus.PAID);
            planService.onOrderDelivered(o);   // tops up supply at home
        }
        if (next == OrderStatus.CANCELLED) {
            o.getItems().forEach(i -> restock(o, i.getMedicine(), i.getQuantity()));
            prescriptionService.releaseUse(o);      // the packs can be ordered again on its prescription
            if (o.getPaymentStatus() == PaymentStatus.PAID && !o.isExchange()) o.setPaymentStatus(PaymentStatus.REFUNDED);
        }
        // MediZon Money spent on a cancelled order goes straight back, less any of the payment charge it paid
        BigDecimal walletBack = refund.wallet();
        if (walletBack.signum() > 0) {
            wallet.credit(o.getUser(), walletBack, "Order " + o.getOrderNumber() + " cancelled", o.getCustomerPath());
            o.setWalletRefunded(o.getWalletRefunded().add(walletBack));
        }

        boolean refunded = onlineBack.signum() > 0 || walletBack.signum() > 0;
        // Like "Order placed" then "Payment received": "Order cancelled" then its own "Refund initiated"
        notifications.notify(o.getUser(), NotificationType.ORDER_UPDATE,
                "Order " + next.getLabel().toLowerCase(),
                (next == OrderStatus.CANCELLED
                        ? "Order " + o.getOrderNumber() + " for ₹" + o.getTotal() + " is cancelled."
                                + (o.getCancelReason() != null ? " " + o.getCancelReason() : "")
                        : o.getKindLabel() + " " + o.getOrderNumber() + (o.isExchange() ? " for exchange " + o.getExchangeNumber() : "")
                                + " is now " + next.getLabel().toLowerCase() + ".")
                        + (next == OrderStatus.SHIPPED && !o.isExchange() ? " Your tax invoice " + o.getInvoiceNumber() + " is ready on the order page." : "")
                        + (next == OrderStatus.OUT_FOR_DELIVERY ? " Our delivery partner is out for delivery with your package." : "")
                        + (next == OrderStatus.DELIVERED ? " Tell us how it went with a quick review." : ""),
                o.getCustomerPath());
        // The refund is its own alert, emailed from the payments address like a return's refund (the order email
        // for the cancellation only says the order is cancelled)
        if (refunded) {
            notifications.notify(o.getUser(), NotificationType.ORDER_UPDATE, "Refund initiated", refundMessage(o, onlineBack, walletBack),
                    o.getCustomerPath());
        }
        events.publishEvent(new OrderEmailService.StatusChanged(o.getId(), next));
        return o;
    }

    /** What a cancelled order gives back: online, to MediZon Money, and the payment charge kept. */
    record Refund(BigDecimal online, BigDecimal wallet, BigDecimal kept) {
        static final Refund NONE = new Refund(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
    }

    /**
     * What cancelling {@code o} refunds. Everything paid comes back except the charge for the way it was paid (card,
     * net banking ...): the gateway keeps its fee, so it isn't refunded. It comes off what was paid online first, then
     * off the MediZon Money when that paid part of it. Nothing online comes back for an unpaid (pay on delivery) order.
     */
    static Refund cancellationRefund(Order o) {
        boolean paid = o.getPaymentStatus() == PaymentStatus.PAID;
        BigDecimal kept = paid && o.hasPaymentFee() ? o.getPaymentFee() : BigDecimal.ZERO;
        BigDecimal online = BigDecimal.ZERO, keptOnline = BigDecimal.ZERO;
        if (o.isPaidOnline() && paid && o.getAmountDue().signum() > 0) {
            keptOnline = kept.min(o.getAmountDue());
            online = o.getAmountDue().subtract(keptOnline);
        }
        BigDecimal wallet = o.getWalletUsed() == null ? BigDecimal.ZERO
                : o.getWalletUsed().subtract(o.getWalletRefunded() == null ? BigDecimal.ZERO : o.getWalletRefunded())
                        .subtract(kept.subtract(keptOnline)).max(BigDecimal.ZERO);
        return new Refund(online, wallet, kept);
    }

    /**
     * A cancelled order's refund, worded like "Payment received": "₹120.00 refunded to your UPI for order MZ1001
     * (refund id rfnd_9). Banks take up to 5-7 working days to show it."
     */
    static String refundMessage(Order o, BigDecimal onlineBack, BigDecimal walletBack) {
        StringBuilder m = new StringBuilder();
        if (onlineBack.signum() > 0) {
            m.append("₹").append(onlineBack).append(" refunded to your ").append(o.getPaymentMethod().getLabel());
            m.append(" for order ").append(o.getOrderNumber());
            if (o.getGatewayRefundId() != null) m.append(" (refund id ").append(o.getGatewayRefundId()).append(")");
            m.append(". Banks take up to 5-7 working days to show it.");
        }
        if (walletBack.signum() > 0) {
            m.append(m.isEmpty() ? "" : " ").append("₹").append(walletBack).append(" is back in your MediZon Money")
                    .append(onlineBack.signum() > 0 ? "" : " for order " + o.getOrderNumber()).append(", ready to use now.");
        }
        return m.toString();
    }

    /** Puts packs back on the shelf of the store that sold them. */
    public void restock(Order o, Medicine m, int packs) {
        if (o.getStore() == null) return;
        storeItems.findByStoreAndMedicine(o.getStore(), m).ifPresent(si -> {
            si.setStock(si.getStock() + packs);
            events.publishEvent(new StockChanged(m.getId()));
        });
    }

    @Transactional
    public void cancelByCustomer(Long orderId, User user) {
        Order o = getForUser(orderId, user);
        if (!o.isCancellable()) throw new BusinessException("This order has shipped and can't be cancelled.");
        updateStatus(o.getId(), OrderStatus.CANCELLED);
    }

    /** "Buy again": copies an old order's items into the cart, skipping what's unavailable at {@code pincode}. */
    @Transactional
    public int reorderToCart(Long orderId, User user, String pincode) {
        Order o = getForUser(orderId, user);
        int added = 0;
        for (OrderItem i : o.getItems()) {
            try {
                // Same packs for the same people, as far as they're still on the account
                List<Member> who = i.getSortedMembers().stream().filter(x -> !x.isRemoved()).toList();
                if (who.isEmpty()) {
                    cartService.add(user, i.getMedicine().getId(), i.getQuantity(), pincode);
                } else {
                    int[] share = i.shareOf(who, i.getQuantity());
                    for (int k = 0; k < who.size(); k++) {
                        if (share[k] > 0) cartService.add(user, i.getMedicine().getId(), share[k], List.of(who.get(k)), pincode);
                    }
                }
                added++;
            } catch (BusinessException ignored) {
                // out of stock or not sold here: skip it
            }
        }
        return added;
    }

    // ------------------------------------------------------------------ queries

    public List<Order> forUser(User user) { return orders.findByUserOrderByCreatedAtDesc(user); }

    public List<Order> recentForUser(User user) { return orders.findTop5ByUserOrderByCreatedAtDesc(user); }

    public Order getForUser(Long id, User user) {
        return orders.findByIdAndUser(id, user).orElseThrow(() -> new NotFoundException("Order not found."));
    }

    public Order get(Long id) { return orders.findById(id).orElseThrow(() -> new NotFoundException("Order not found.")); }

    /** The other orders placed in the same checkout as this one. */
    public List<Order> placedWith(Order o) {
        if (o.getCheckoutRef() == null) return List.of();
        return orders.findByCheckoutRefOrderByIdAsc(o.getCheckoutRef()).stream().filter(x -> !x.getId().equals(o.getId())).toList();
    }

        /**
     * Up to {@link PeriodFilter#LIMIT} orders for the back office, newest first: one store's or every customer's, in
     * a status or all, placed in the filter's period, or with an order number containing {@code search} (any date).
     */
    @Transactional(readOnly = true)
    public List<Order> adminList(OrderStatus status, Store store, PeriodFilter period, String search) {
        return orders.findAll(adminScope(store, period, search).and(statusIn(status == null ? null : EnumSet.of(status))),
                PeriodFilter.newest()).getContent();
    }

    /** Number of orders in each status, in pipeline order, for the same store, period or search. */
    public Map<OrderStatus, Long> adminCounts(Store store, PeriodFilter period, String search) {
        Specification<Order> scope = adminScope(store, period, search);
        Map<OrderStatus, Long> counts = new EnumMap<>(OrderStatus.class);
        for (OrderStatus s : OrderStatus.values()) counts.put(s, orders.count(scope.and(statusIn(EnumSet.of(s)))));
        return counts;
    }

    /** A customer's orders in these statuses placed in the period, newest {@link PeriodFilter#LIMIT}. */
    @Transactional(readOnly = true)
    public List<Order> forUser(User user, Set<OrderStatus> statuses, PeriodFilter period) {
        return orders.findAll(userScope(user, period).and(statusIn(statuses)), PeriodFilter.newest()).getContent();
    }

    public long countForUser(User user, Set<OrderStatus> statuses, PeriodFilter period) {
        return orders.count(userScope(user, period).and(statusIn(statuses)));
    }

    /** The first year the Orders filter offers: when this customer (or, for staff, anyone) first ordered. */
    public Integer firstOrderYear(User customer) {
        LocalDateTime first = customer == null ? orders.firstCreatedAt() : orders.firstCreatedAt(customer);
        return first == null ? null : first.getYear();
    }

    private static Specification<Order> adminScope(Store store, PeriodFilter period, String search) {
        Specification<Order> who = store != null ? (r, q, cb) -> cb.equal(r.get("store"), store)
                : (r, q, cb) -> cb.equal(r.get("user").get("role"), Role.CUSTOMER);
        return who.and(period.matching("createdAt", "orderNumber", search));
    }

    private static Specification<Order> userScope(User user, PeriodFilter period) {
        Specification<Order> mine = (r, q, cb) -> cb.equal(r.get("user"), user);
        return mine.and(period.matching("createdAt", "orderNumber", null));
    }

    private static Specification<Order> statusIn(Set<OrderStatus> statuses) {
        return (r, q, cb) -> statuses == null ? cb.conjunction() : r.get("status").in(statuses);
    }
}
