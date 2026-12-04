package com.medizon.service;

import com.medizon.domain.*;
import com.medizon.dto.AddressForm;
import com.medizon.dto.PeriodFilter;
import com.medizon.dto.ReturnPickupForm;
import com.medizon.payment.PaymentGateways;
import com.medizon.repository.ReturnRequestRepository;
import com.medizon.repository.UserRepository;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Returns: the customer picks packs from a delivered order and gives a reason and photos, then where to collect them
 * from and where the refund goes; the store that sold it (or the admin) approves or rejects; approved returns are
 * picked up (supply at home goes down, packs optionally go back on that store's shelf) and refunded: into MediZon Money
 * at once, or to UPI / a bank account / the card a few days after pickup (see {@link RefundMode#days}). Refunds are
 * what was paid for the packs, after any promo.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReturnService {

    public static final int MAX_IMAGES = 3;

    private static final Pattern PIN_IN_TEXT = Pattern.compile("(?<![0-9])[1-9][0-9]{5}(?![0-9])");
    private static final Pattern UPI_ID = Pattern.compile("^[a-zA-Z0-9._-]{2,256}@[a-zA-Z]{2,64}$");
    private static final Pattern ACCOUNT_NUMBER = Pattern.compile("^[0-9]{9,18}$");
    private static final Pattern IFSC = Pattern.compile("^[A-Z]{4}0[A-Z0-9]{6}$");

    private final ReturnRequestRepository returns;
    private final OrderService orderService;
    private final MedicationPlanService planService;
    private final FileStorageService storage;
    private final NotificationService notifications;
    private final StaffAlerts staffAlerts;
    private final AddressService addressService;
    private final DeliveryAreaService deliveryAreas;
    private final Validator validator;
    private final WalletService wallet;
    private final ReturnSettingsService settings;
    private final PaymentGateways gateways;

    // ------------------------------------------------------------------ customer

    /** Last day a return can be requested. */
    public LocalDate returnBy(Order o) {
        return o.getDeliveredAt() == null ? null : o.getDeliveredAt().toLocalDate().plusDays(settings.get().getReturnWindowDays());
    }

    /** Does the order have anything that can be returned at all? Orders of only non-returnable items have no return option. */
    public boolean hasReturnableItems(Order o) {
        return o.getItems().stream().anyMatch(OrderItem::isReturnable);
    }

    /** Why the order can't be returned right now, or empty if it can. */
    public Optional<String> blocker(Order o) {
        if (!hasReturnableItems(o)) return Optional.of("The items in this order can't be returned.");
        if (o.getStatus() != OrderStatus.DELIVERED) return Optional.of("Returns open once the order is delivered.");
        if (LocalDate.now().isAfter(returnBy(o))) {
            return Optional.of("The return window closed on " + returnBy(o).format(DateTimeFormatter.ofPattern("d MMM yyyy")) + ".");
        }
        if (returns.findByOrderOrderByCreatedAtDesc(o).stream().anyMatch(ReturnRequest::isOpen)) {
            return Optional.of("A return or exchange for this order is already in progress.");
        }
        if (returnable(o).values().stream().allMatch(q -> q == 0)) return Optional.of("Everything returnable in this order has been returned.");
        return Optional.empty();
    }

    /** Packs of each returnable order line (by id) that can still be returned. Non-returnable lines are left out. */
    public Map<Long, Integer> returnable(Order o) {
        Map<Long, Integer> out = new LinkedHashMap<>();
        remaining(o).forEach((id, left) -> {
            if (o.getItems().stream().anyMatch(i -> i.getId().equals(id) && i.isReturnable())) out.put(id, left);
        });
        return out;
    }

    /** Packs of every order line (by id) not yet returned, returnable or not. */
    private Map<Long, Integer> remaining(Order o) {
        Map<Long, Integer> out = new LinkedHashMap<>();
        for (OrderItem i : o.getItems()) {
            long done = returns.returnedQuantity(i, EnumSet.of(ReturnStatus.REJECTED, ReturnStatus.CANCELLED));
            out.put(i.getId(), (int) Math.max(0, i.getQuantity() - done));
        }
        return out;
    }

    /**
     * A pickup day for a return requested today, in the admin's range. No courier slots yet, so the day is picked at
     * random in it; staff can move it on the return.
     */
    public LocalDate pickupDate() {
        ReturnSettings s = settings.get();
        return LocalDate.now().plusDays(ThreadLocalRandom.current().nextInt(s.getPickupMinDays(), s.getPickupMaxDays() + 1));
    }

    /** The date the form showed, while it's still in the pickup range; otherwise a fresh one. */
    LocalDate pickupDate(LocalDate shown) {
        LocalDate today = LocalDate.now();
        ReturnSettings s = settings.get();
        boolean ok = shown != null && !shown.isBefore(today.plusDays(s.getPickupMinDays())) && !shown.isAfter(today.plusDays(s.getPickupMaxDays()));
        return ok ? shown : pickupDate();
    }

    /** The PIN code of the address the order went to (the last one in the snapshot), or null. */
    public static String orderPincode(Order o) {
        if (o.getShippingAddress() == null) return null;
        Matcher m = PIN_IN_TEXT.matcher(o.getShippingAddress());
        String pin = null;
        while (m.find()) pin = m.group();
        return pin;
    }

    /** Can the packs be collected from where the order was delivered? */
    public boolean canPickUpFromOrderAddress(Order o) {
        return deliveryAreas.isServiceable(orderPincode(o));
    }

    @Transactional
    public ReturnRequest request(User user, Long orderId, List<Long> itemIds, List<Integer> quantities,
                                 ReturnReason reason, String details, List<MultipartFile> images, ReturnPickupForm pickup) {
        return request(user, orderId, ReturnKind.RETURN, itemIds, quantities, reason, details, images, pickup);
    }

    /**
     * A return (refund) or an exchange (the same packs again, sent as a free replacement order once approved). Both
     * take the same packs, reason, photos and pickup; only a return asks where the refund goes.
     */
    @Transactional
    public ReturnRequest request(User user, Long orderId, ReturnKind kind, List<Long> itemIds, List<Integer> quantities,
                                 ReturnReason reason, String details, List<MultipartFile> images, ReturnPickupForm pickup) {
        ReturnKind kd = kind == null ? ReturnKind.RETURN : kind;
        Order o = lockedOrder(orderService.getForUser(orderId, user));
        blocker(o).ifPresent(b -> { throw new BusinessException(b); });
        if (reason == null) throw new BusinessException("Choose a reason for the " + kd.getNoun() + ".");
        if (!kd.allows(reason)) {
            throw new BusinessException("An exchange is for damaged, wrong, expired or faulty packs. To send back something you no longer need, choose Return.");
        }
        String d = details == null ? "" : details.trim();
        if (reason == ReturnReason.OTHER && d.isEmpty()) throw new BusinessException("Tell us what's wrong.");
        if (d.length() > 1000) throw new BusinessException("Keep the description under 1000 characters.");

        List<MultipartFile> photos = images == null ? List.of() : images.stream().filter(f -> f != null && !f.isEmpty()).toList();
        if (photos.isEmpty()) throw new BusinessException("Add at least one photo of the medicine and its packaging.");
        if (photos.size() > MAX_IMAGES) throw new BusinessException("Add at most " + MAX_IMAGES + " photos.");

        ReturnRequest r = new ReturnRequest();
        r.setKind(kd);
        r.setReturnNumber(newReturnNumber(kd));
        r.setOrder(o);
        r.setUser(user);
        r.setReason(reason);
        r.setDetails(d.isEmpty() ? null : d);

        Map<Long, Integer> left = returnable(o);
        Map<Long, OrderItem> byId = new HashMap<>();
        o.getItems().forEach(i -> byId.put(i.getId(), i));
        BigDecimal refund = BigDecimal.ZERO;
        for (int k = 0; itemIds != null && k < itemIds.size(); k++) {
            int qty = quantities != null && k < quantities.size() && quantities.get(k) != null ? quantities.get(k) : 0;
            if (qty <= 0) continue;
            OrderItem item = byId.get(itemIds.get(k));
            if (item == null) throw new BusinessException("That item isn't part of this order.");
            if (!item.isReturnable()) throw new BusinessException(item.getMedicineName() + " can't be returned.");
            if (qty > left.getOrDefault(item.getId(), 0)) {
                throw new BusinessException("You can " + kd.getNoun() + " at most " + left.get(item.getId()) + " pack(s) of " + item.getMedicineName() + ".");
            }
            ReturnItem ri = new ReturnItem();
            ri.setOrderItem(item);
            ri.setQuantity(qty);
            ri.setAmount(paidFor(item, qty));
            r.addItem(ri);
            refund = refund.add(ri.getAmount());
        }
        if (r.getItems().isEmpty()) throw new BusinessException("Choose the packs you want to " + kd.getNoun() + ".");
        // An exchange sends the same packs again instead of money back
        r.setRefundAmount(kd == ReturnKind.EXCHANGE ? BigDecimal.ZERO : refund);

        ReturnPickupForm p = pickup == null ? new ReturnPickupForm() : pickup;
        if (kd == ReturnKind.RETURN) setRefundTo(r, o, p);
        setPickup(r, user, o, p);   // last check: it may save a new address

        photos.forEach(f -> r.getImages().add(new ReturnImage(storage.storeReturnImage(f), storage.typeOf(f))));
        returns.save(r);

        notifications.notify(user, NotificationType.RETURN_UPDATE, kd.getLabel() + " requested",
                "We got your " + kd.getNoun() + " request " + r.getReturnNumber() + " for order " + o.getOrderNumber()
                        + ". We'll review it and the photos, usually within a day."
                        + (kd == ReturnKind.EXCHANGE ? " Once it's approved we send you a replacement of the same "
                        + r.getPackCount() + " pack(s), free of charge, and collect the old ones" : " Pickup is planned")
                        + (kd == ReturnKind.EXCHANGE ? " on " : " for ") + day(r.getPickupDate()) + ".", o.getCustomerPath());
        staffAlerts.notifyStore(o.getStore(), true, NotificationType.RETURN_UPDATE, kd.getLabel() + " to review: " + r.getReturnNumber(),
                user.getFullName() + " wants to " + kd.getNoun() + " " + r.getPackCount() + " pack(s) from order " + o.getOrderNumber()
                        + " (" + reason.getLabel().toLowerCase() + ").", "/admin/returns/" + r.getId());
        return r;
    }

    private void setPickup(ReturnRequest r, User user, Order o, ReturnPickupForm f) {
        String from = f.getPickupFrom() == null || f.getPickupFrom().isBlank() ? ReturnPickupForm.ORDER_ADDRESS : f.getPickupFrom();
        String name, phone, address, pin;
        if (from.equals(ReturnPickupForm.ORDER_ADDRESS)) {
            name = o.getDeliverTo();
            phone = o.getContactPhone();
            address = o.getShippingAddress();
            pin = orderPincode(o);
        } else if (from.equals(ReturnPickupForm.NEW_ADDRESS)) {
            AddressForm a = f.getNewAddress() == null ? new AddressForm() : f.getNewAddress();
            a.setId(null);
            a.setMakeDefault(false);
            validator.validate(a).stream().map(ConstraintViolation::getMessage).sorted().findFirst()
                    .ifPresent(m -> { throw new BusinessException("Pickup address: " + m + "."); });
            pin = DeliveryAreaService.normalize(a.getPincode());
            requirePickupArea(pin);
            Address typed;
            if (f.isSaveAddress()) {
                typed = addressService.save(user, a);
            } else {
                typed = new Address();
                typed.setAddressLine(a.getAddressLine().trim());
                typed.setArea(a.getArea());
                typed.setLandmark(a.getLandmark());
                typed.setCity(a.getCity().trim());
                typed.setState(a.getState());
                typed.setPincode(pin);
            }
            name = a.getReceiverName().trim();
            phone = a.getReceiverPhone().trim();
            address = typed.getFormatted();
        } else {
            Address a;
            try {
                a = addressService.get(Long.valueOf(from), user);
            } catch (NumberFormatException e) {
                throw new BusinessException("Choose where we should pick the packs up from.");
            }
            name = a.getReceiverName();
            phone = a.getReceiverPhone();
            address = a.getFormatted();
            pin = a.getPincode();
        }
        requirePickupArea(pin);
        r.setPickupName(name);
        r.setPickupPhone(phone);
        r.setPickupAddress(address);
        r.setPickupDate(pickupDate(f.getPickupDate()));
        if (r.getRefundMode() != null) r.setRefundDays(r.getRefundMode().days(o.getPaymentMethod(), settings.get()));
    }

    private void requirePickupArea(String pincode) {
        if (pincode == null) throw new BusinessException("The pickup address needs a valid 6 digit PIN code.");
        if (!deliveryAreas.isServiceable(pincode)) {
            throw new BusinessException("Sorry, we can't pick up from PIN code " + pincode + " yet. Choose another address.");
        }
    }

    /** What the customer paid for {@code qty} packs of the line: its share of the promo is not refunded. */
    static BigDecimal paidFor(OrderItem item, int qty) {
        if (qty >= item.getQuantity()) return item.getNetTotal();
        return item.getNetTotal().multiply(BigDecimal.valueOf(qty)).divide(BigDecimal.valueOf(item.getQuantity()), 2, java.math.RoundingMode.DOWN);
    }

    /**
     * Orders paid all in MediZon Money go back to it; prepaid orders to the method used or MediZon Money; cash orders
     * to MediZon Money, a UPI ID or a bank account.
     */
    private void setRefundTo(ReturnRequest r, Order o, ReturnPickupForm f) {
        if (o.getPaymentMethod() == PaymentMethod.WALLET || f.getRefundMode() == RefundMode.WALLET) {
            r.setRefundMode(RefundMode.WALLET);
            return;
        }
        if (!o.getPaymentMethod().isOnDelivery()) {
            r.setRefundMode(RefundMode.ORIGINAL);
            return;
        }
        if (f.getRefundMode() == RefundMode.UPI) {
            String upi = f.getUpiId() == null ? "" : f.getUpiId().trim();
            if (!UPI_ID.matcher(upi).matches()) throw new BusinessException("Enter a valid UPI ID, like name@okbank.");
            r.setRefundMode(RefundMode.UPI);
            r.setRefundUpiId(upi);
        } else if (f.getRefundMode() == RefundMode.BANK) {
            String holder = f.getAccountName() == null ? "" : f.getAccountName().trim();
            String number = digits(f.getAccountNumber());
            String ifsc = f.getIfsc() == null ? "" : f.getIfsc().trim().toUpperCase(Locale.ROOT);
            if (holder.isEmpty() || holder.length() > 80) throw new BusinessException("Enter the account holder's name as the bank has it.");
            if (!ACCOUNT_NUMBER.matcher(number).matches()) throw new BusinessException("Enter a bank account number of 9 to 18 digits.");
            if (!number.equals(digits(f.getConfirmAccountNumber()))) throw new BusinessException("The account numbers don't match.");
            if (!IFSC.matcher(ifsc).matches()) throw new BusinessException("Enter a valid 11 character IFSC, like HDFC0001234.");
            r.setRefundMode(RefundMode.BANK);
            r.setRefundAccountName(holder);
            r.setRefundAccountNumber(number);
            r.setRefundIfsc(ifsc);
        } else {
            throw new BusinessException("This order was paid in cash. Choose MediZon Money, UPI or a bank account for the refund.");
        }
    }

    private static String digits(String s) { return s == null ? "" : s.replaceAll("\\s+", ""); }

    public List<ReturnRequest> forOrder(Order o) { return returns.findByOrderOrderByCreatedAtDesc(o); }

    public List<ReturnRequest> forUser(User user) { return returns.findByUserOrderByCreatedAtDesc(user); }

    /** The customer, the admin and the store that sold the order can see a return's photos; anyone else gets "not found". */
    @Transactional(readOnly = true)
    public ReturnImage image(Long returnId, int index, User viewer) {
        ReturnRequest r = viewer.isAdmin() ? get(returnId)
                : viewer.isStoreStaff() ? returns.findById(returnId)
                        .filter(x -> viewer.getStore() != null && x.getOrder().getStore() != null
                                && viewer.getStore().getId().equals(x.getOrder().getStore().getId()))
                        .orElseThrow(() -> new NotFoundException("File not found."))
                : returns.findByIdAndUser(returnId, viewer).orElseThrow(() -> new NotFoundException("File not found."));
        if (index < 0 || index >= r.getImages().size()) throw new NotFoundException("File not found.");
        return r.getImages().get(index);
    }

    public Resource file(ReturnImage image) { return storage.load(image.getStoredFileName()); }

    // ------------------------------------------------------------------ raised or cancelled by staff

    /**
     * Why staff can't raise a return on the order right now, or empty if they can. Unlike the customer, staff aren't
     * held to the return window and may take back any line, returnable or not: it's their call, e.g. after a support
     * ticket about a rejected return.
     */
    public Optional<String> staffBlocker(Order o) {
        if (o.getStatus() != OrderStatus.DELIVERED) return Optional.of("A return can be raised once the order is delivered.");
        if (returns.findByOrderOrderByCreatedAtDesc(o).stream().anyMatch(ReturnRequest::isOpen)) {
            return Optional.of("A return for this order is already in progress. Cancel it first to raise a new one.");
        }
        if (remaining(o).values().stream().allMatch(q -> q == 0)) return Optional.of("Everything in this order has been returned.");
        return Optional.empty();
    }

    /** Packs of every order line (by id) staff can still take back. */
    public Map<Long, Integer> staffReturnable(Order o) { return remaining(o); }

    /**
     * A return raised by staff for the customer. It is approved at once and from then on runs like any other: the
     * customer sees an ordinary approved return with its pickup and refund, while the back office keeps who raised it
     * and why ({@link ReturnRequest#getRaisedBy()}, {@link ReturnRequest#getStaffNote()}). The packs are collected from
     * where the order was delivered.
     */
    @Transactional
    public ReturnRequest raiseForCustomer(User staff, Long orderId, List<Long> itemIds, List<Integer> quantities,
                                         ReturnReason reason, String customerNote, String staffNote, LocalDate pickupDay,
                                         ReturnPickupForm refund) {
        return raiseForCustomer(staff, orderId, ReturnKind.RETURN, itemIds, quantities, reason, customerNote, staffNote, pickupDay, refund);
    }

    /**
     * As above, as a return or an exchange. A staff exchange is approved at once like a staff return: its free
     * replacement order is created straight away (from the store's stock) and nothing is refunded.
     */
    @Transactional
    public ReturnRequest raiseForCustomer(User staff, Long orderId, ReturnKind kind, List<Long> itemIds, List<Integer> quantities,
                                         ReturnReason reason, String customerNote, String staffNote, LocalDate pickupDay,
                                         ReturnPickupForm refund) {
        ReturnKind kd = kind == null ? ReturnKind.RETURN : kind;
        Order o = lockedOrder(orderService.get(orderId));
        staffBlocker(o).ifPresent(b -> { throw new BusinessException(b); });
        // A UPI ID or bank account typed by staff could be anyone's: only the admin sends a return's money there
        if (!staff.isAdmin() && refund != null && (refund.getRefundMode() == RefundMode.UPI || refund.getRefundMode() == RefundMode.BANK)) {
            throw new BusinessException("Only the admin can send a refund to a UPI ID or bank account. Choose MediZon Money, "
                    + "or ask the customer to request the return from their order.");
        }
        if (reason == null) throw new BusinessException("Choose a reason for the " + kd.getNoun() + ".");
        if (!kd.allows(reason)) {
            throw new BusinessException("An exchange is for damaged, wrong, expired or faulty packs. For packs no longer needed, raise a return.");
        }
        String why = clean(staffNote);
        if (why == null) throw new BusinessException("Say why you're raising this " + kd.getNoun() + ", e.g. the support ticket it settles. Only staff see this.");
        String note = clean(customerNote);
        if (why.length() > 1000 || (note != null && note.length() > 1000)) throw new BusinessException("Keep each note under 1000 characters.");
        LocalDate day = pickupDay == null ? pickupDate() : pickupDay;
        if (day.isBefore(LocalDate.now())) throw new BusinessException("Choose today or a later day for the pickup.");
        if (day.isAfter(LocalDate.now().plusDays(30))) throw new BusinessException("Choose a pickup day within the next 30 days.");

        ReturnRequest r = new ReturnRequest();
        r.setKind(kd);
        r.setReturnNumber(newReturnNumber(kd));
        r.setOrder(o);
        r.setUser(o.getUser());
        r.setReason(reason);

        Map<Long, Integer> left = remaining(o);
        Map<Long, OrderItem> byId = new HashMap<>();
        o.getItems().forEach(i -> byId.put(i.getId(), i));
        BigDecimal total = BigDecimal.ZERO;
        for (int k = 0; itemIds != null && k < itemIds.size(); k++) {
            int qty = quantities != null && k < quantities.size() && quantities.get(k) != null ? quantities.get(k) : 0;
            if (qty <= 0) continue;
            OrderItem item = byId.get(itemIds.get(k));
            if (item == null) throw new BusinessException("That item isn't part of this order.");
            if (qty > left.getOrDefault(item.getId(), 0)) {
                throw new BusinessException("At most " + left.get(item.getId()) + " pack(s) of " + item.getMedicineName() + " can be returned.");
            }
            ReturnItem ri = new ReturnItem();
            ri.setOrderItem(item);
            ri.setQuantity(qty);
            ri.setAmount(paidFor(item, qty));
            r.addItem(ri);
            total = total.add(ri.getAmount());
        }
        if (r.getItems().isEmpty()) throw new BusinessException("Choose the packs to take back.");
        if (kd == ReturnKind.EXCHANGE) {
            r.setRefundAmount(BigDecimal.ZERO);          // the same packs go out again instead
        } else {
            r.setRefundAmount(total);
            setRefundTo(r, o, refund == null ? new ReturnPickupForm() : refund);
        }

        r.setPickupName(o.getDeliverTo());
        r.setPickupPhone(o.getContactPhone());
        r.setPickupAddress(o.getShippingAddress());
        r.setPickupDate(day);
        if (r.getRefundMode() != null) r.setRefundDays(r.getRefundMode().days(o.getPaymentMethod(), settings.get()));

        r.setRaisedBy(staffName(staff));
        r.setStaffNote(why);
        r.setAdminNote(note);
        if (needsAdmin(staff, total)) {
            // Store staff alone can't send this much back (or out again, for an exchange): the admin approves it first
            r.setStatus(ReturnStatus.REQUESTED);
            returns.save(r);
            notifyCustomer(r, r.getKind().getLabel() + " requested", r.getKind().getLabel() + " " + r.getReturnNumber()
                    + " for order " + o.getOrderNumber() + " has been requested for you and is being reviewed. We'll let you know once it's approved.");
            staffAlerts.notify(Role.ADMIN, NotificationType.RETURN_UPDATE, r.getKind().getLabel() + " to approve: " + r.getReturnNumber(),
                    staffName(staff) + " raised a " + r.getKind().getNoun() + " of ₹" + total + " (" + r.getPackCount()
                            + " pack(s)) from order " + o.getOrderNumber() + ". Above ₹" + settings.get().getStaffApprovalAbove()
                            + ", it needs your approval.", "/admin/returns/" + r.getId());
            return r;
        }
        r.setStatus(ReturnStatus.APPROVED);
        r.setDecidedAt(LocalDateTime.now());
        returns.save(r);

        if (kd == ReturnKind.EXCHANGE) {
            // Stops here, rolling everything back, when the store hasn't the packs to send
            Order replacement = orderService.createReplacement(r);
            r.setReplacementOrder(replacement);
            notifyCustomer(r, "Exchange approved", "Exchange " + r.getReturnNumber() + " for order " + o.getOrderNumber()
                    + " is approved. Your replacement order " + replacement.getOrderNumber() + " (" + r.getPackCount()
                    + " pack(s), free of charge) is confirmed and expected by " + day(replacement.getExpectedBy())
                    + ". Keep the old packs ready; our delivery partner will collect them on " + day(day) + "."
                    + (note == null ? "" : " Note: " + note));
            if (!staff.isStoreStaff()) {
                staffAlerts.notifyStore(o.getStore(), false, NotificationType.RETURN_UPDATE, "Exchange raised: " + r.getReturnNumber(),
                        staffName(staff) + " raised an exchange of " + r.getPackCount() + " pack(s) from order " + o.getOrderNumber()
                                + ". Replacement order " + replacement.getOrderNumber() + " is confirmed; pickup " + day(day) + ".",
                        "/admin/returns/" + r.getId());
            }
            return r;
        }

        notifyCustomer(r, "Return approved", "Return " + r.getReturnNumber() + " for order " + o.getOrderNumber()
                + " is approved. Keep the packs ready; our delivery partner will pick them up on " + day(day) + "."
                + " Refund: ₹" + total + (r.getRefundTo() == null ? "." : " to " + r.getRefundTo() + ".")
                + (note == null ? "" : " Note: " + note));
        if (!staff.isStoreStaff()) {
            staffAlerts.notifyStore(o.getStore(), false, NotificationType.RETURN_UPDATE, "Return raised: " + r.getReturnNumber(),
                    staffName(staff) + " raised a return of " + r.getPackCount() + " pack(s) from order " + o.getOrderNumber()
                            + ". Pickup " + day(day) + ".", "/admin/returns/" + r.getId());
        }
        return r;
    }

    /**
     * Calls off a return before its packs are collected: nothing is picked up or refunded, and the packs count as not
     * returned, so another return can be raised for them. The customer is told why.
     */
    @Transactional
    public ReturnRequest cancel(Long id, User staff, String reason) {
        String why = clean(reason);
        if (why == null) throw new BusinessException("Say why the return is cancelled; the customer sees this.");
        if (why.length() > 1000) throw new BusinessException("Keep the reason under 1000 characters.");
        ReturnRequest r = locked(get(id));
        if (!r.getStatus().isCancellable()) {
            throw new BusinessException("A return that is " + r.getStatus().getLabel().toLowerCase()
                    + " can't be cancelled; only one whose packs haven't been collected can.");
        }
        // An exchange's replacement is called off with it, unless it's already on its way
        Order replacement = r.getReplacementOrder();
        if (replacement != null && replacement.getStatus() != OrderStatus.CANCELLED) {
            if (replacement.getStatus() != OrderStatus.CONFIRMED) {
                throw new BusinessException("Replacement order " + replacement.getOrderNumber() + " is already "
                        + replacement.getStatus().getLabel().toLowerCase() + ", so this exchange can't be cancelled. Mark the old packs picked up instead.");
            }
            String exchangeOff = "Exchange " + r.getReturnNumber() + " was cancelled.";
            orderService.updateStatus(replacement.getId(), OrderStatus.CANCELLED, locked -> locked.setCancelReason(exchangeOff));
        }
        r.setStatus(ReturnStatus.CANCELLED);
        r.setCancelledAt(LocalDateTime.now());
        r.setCancelledBy(staffName(staff));
        r.setCancelReason(why);
        notifyCustomer(r, r.getKind().getLabel() + " cancelled", r.getTitle() + " for order " + r.getOrder().getOrderNumber()
                + " is cancelled, so nothing will be picked up" + (r.isExchange() ? " or sent" : "") + ". Reason: " + why);
        return r;
    }

    /** "Asha Rao, Main Store" for a store's staff, "Asha Rao, Admin" for the admin. */
    static String staffName(User staff) {
        String name = staff.getFullName() == null || staff.getFullName().isBlank() ? staff.getEmail() : staff.getFullName();
        String where = staff.isStoreStaff() && staff.getStore() != null ? staff.getStore().getName() : staff.isAdmin() ? "Admin" : "Staff";
        String s = name + ", " + where;
        return s.length() > 160 ? s.substring(0, 160) : s;
    }

    private static String clean(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    // ------------------------------------------------------------------ admin

    public ReturnRequest get(Long id) {
        return returns.findById(id).orElseThrow(() -> new NotFoundException("Return not found."));
    }

    /** Not in the constructor: unit tests build this service by hand, without JPA. */
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    /**
     * The return read again under a row lock, then its order: a double click, two staff, or a manual refund at the same
     * moment as {@link #refundDue()} would otherwise each pay it out. Lock order: return, order, customer, stock.
     */
    private ReturnRequest locked(ReturnRequest r) {
        if (entityManager == null) return r;          // unit tests without JPA
        entityManager.refresh(r, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        entityManager.refresh(r.getOrder(), jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        return r;
    }

    /** The order read again under its lock before a new return claims its packs (two requests at once). */
    private Order lockedOrder(Order o) {
        if (entityManager == null) return o;
        entityManager.refresh(o, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        return o;
    }

    /**
     * Up to {@link PeriodFilter#LIMIT} returns for the back office, newest first: one store's or all, in a status or
     * all, requested in the filter's period, or with a return number containing {@code search} (any date).
     */
    @Transactional(readOnly = true)
    public List<ReturnRequest> adminList(ReturnStatus status, Store store, PeriodFilter period, String search) {
        return returns.findAll(adminScope(store, period, search).and(statusIs(status)), PeriodFilter.newest()).getContent();
    }

    public Map<ReturnStatus, Long> adminCounts(Store store, PeriodFilter period, String search) {
        Specification<ReturnRequest> scope = adminScope(store, period, search);
        Map<ReturnStatus, Long> counts = new EnumMap<>(ReturnStatus.class);
        for (ReturnStatus s : ReturnStatus.values()) counts.put(s, returns.count(scope.and(statusIs(s))));
        return counts;
    }

    /** A customer's returns requested in the period, newest {@link PeriodFilter#LIMIT}. */
    @Transactional(readOnly = true)
    public List<ReturnRequest> forUser(User user, PeriodFilter period) {
        return returns.findAll(mine(user, period), PeriodFilter.newest()).getContent();
    }

    public long countForUser(User user, PeriodFilter period) { return returns.count(mine(user, period)); }

    /** The first year the Returns filter offers. */
    public Integer firstReturnYear() {
        LocalDateTime first = returns.firstCreatedAt();
        return first == null ? null : first.getYear();
    }

    private static Specification<ReturnRequest> adminScope(Store store, PeriodFilter period, String search) {
        Specification<ReturnRequest> where = period.matching("createdAt", "returnNumber", search);
        return store == null ? where : where.and((r, q, cb) -> cb.equal(r.get("order").get("store"), store));
    }

    private static Specification<ReturnRequest> mine(User user, PeriodFilter period) {
        Specification<ReturnRequest> mine = (r, q, cb) -> cb.equal(r.get("user"), user);
        return mine.and(period.matching("createdAt", "returnNumber", null));
    }

    private static Specification<ReturnRequest> statusIs(ReturnStatus status) {
        return (r, q, cb) -> status == null ? cb.conjunction() : cb.equal(r.get("status"), status);
    }

    public long countAwaitingReview(Store store) {
        return store == null ? returns.countByStatus(ReturnStatus.REQUESTED) : returns.countByOrderStoreAndStatus(store, ReturnStatus.REQUESTED);
    }

    public long countAwaitingReview() { return returns.countByStatus(ReturnStatus.REQUESTED); }

    public BigDecimal totalRefunded() { return returns.totalRefunded(ReturnStatus.REFUNDED); }

    /** Whether a return {@code staff} raise for {@code value} waits for the admin: store staff, above the setting. */
    boolean needsAdmin(User staff, BigDecimal value) {
        return !staff.isAdmin() && value.compareTo(BigDecimal.valueOf(settings.get().getStaffApprovalAbove())) > 0;
    }

    /** Whether {@code staff} may approve or reject {@code r}: one store staff raised waits for the admin. */
    public static boolean canDecide(ReturnRequest r, User staff) {
        return staff.isAdmin() || !r.isRaisedByStaff();
    }

    @Transactional
    public ReturnRequest decide(Long id, boolean approve, String note, User staff) {
        if (!canDecide(get(id), staff)) {
            throw new BusinessException("This was raised by store staff and needs the admin's approval.");
        }
        ReturnRequest r = move(id, approve ? ReturnStatus.APPROVED : ReturnStatus.REJECTED);
        String n = note == null || note.isBlank() ? null : note.trim();
        if (!approve && n == null) throw new BusinessException("Say why the " + r.getKind().getNoun() + " is rejected; the customer sees this.");
        r.setAdminNote(n);
        r.setDecidedAt(LocalDateTime.now());
        // Approved on or after the planned day: book the next one
        if (approve && r.getPickupDate() != null && r.getPickupDate().isBefore(LocalDate.now().plusDays(Math.max(1, settings.get().getPickupMinDays())))) {
            r.setPickupDate(pickupDate());
        }
        if (approve && r.isExchange()) {
            // The replacement ships as its own order, already confirmed and free; the old packs are collected meanwhile
            Order replacement = orderService.createReplacement(r);
            r.setReplacementOrder(replacement);
            notifyCustomer(r, "Exchange approved", "Exchange " + r.getReturnNumber() + " is approved. Your replacement order "
                    + replacement.getOrderNumber() + " (" + r.getPackCount() + " pack(s), free of charge) is confirmed and expected by "
                    + day(replacement.getExpectedBy()) + ". Keep the old packs ready; our delivery partner will collect them"
                    + (r.getPickupDate() == null ? "." : " on " + day(r.getPickupDate()) + ".")
                    + (n == null ? "" : " Note: " + n));
            return r;
        }
        notifyCustomer(r, approve ? r.getKind().getLabel() + " approved" : r.getKind().getLabel() + " not approved", approve
                ? "Return " + r.getReturnNumber() + " is approved. Keep the packs ready; our delivery partner will pick them up"
                + (r.getPickupDate() == null ? "." : " on " + day(r.getPickupDate()) + ".")
                + (n == null ? "" : " Note: " + n)
                : r.getTitle() + " couldn't be approved: " + n);
        return r;
    }

    @Transactional
    public ReturnRequest markPickedUp(Long id, boolean restock) {
        ReturnRequest r = move(id, ReturnStatus.PICKED_UP);
        wallet.lockCustomer(r.getUser());       // before restocking: order, customer, stock
        r.setPickedUpAt(LocalDateTime.now());
        for (ReturnItem ri : r.getItems()) {
            planService.onItemsReturned(ri.getOrderItem(), ri.getQuantity());
            if (restock) orderService.restock(r.getOrder(), ri.getOrderItem().getMedicine(), ri.getQuantity());
        }
        r.setRestocked(restock);

        // An exchange is done once the old packs are back: the replacement order carries on by itself
        if (r.isExchange()) {
            r.setStatus(ReturnStatus.EXCHANGED);
            Order replacement = r.getReplacementOrder();
            notifyCustomer(r, "Exchange picked up", "We've collected the old packs for exchange " + r.getReturnNumber() + "."
                    + (replacement == null ? ""
                    : replacement.getStatus() == OrderStatus.DELIVERED ? " Your replacement order " + replacement.getOrderNumber() + " was delivered, so this exchange is complete."
                    : " Your replacement order " + replacement.getOrderNumber() + " is " + replacement.getStatus().getLabel().toLowerCase()
                    + (replacement.getExpectedBy() == null ? "." : ", expected by " + day(replacement.getExpectedBy()) + ".")));
            return r;
        }

        // MediZon Money is paid at once: all of it when chosen, else whatever of the order it paid for
        Order o = r.getOrder();
        BigDecimal walletLeft = o.getWalletUsed().subtract(o.getWalletRefunded()).max(BigDecimal.ZERO);
        BigDecimal toWallet = r.getRefundMode() == RefundMode.WALLET ? r.getRefundAmount() : r.getRefundAmount().min(walletLeft);
        if (toWallet.signum() > 0) {
            wallet.credit(r.getUser(), toWallet, "Refund for return " + r.getReturnNumber(), o.getCustomerPath());
            o.setWalletRefunded(o.getWalletRefunded().add(toWallet.min(walletLeft)));
            r.setWalletRefund(toWallet);
        }
        if (r.getPayoutAmount().signum() <= 0) {
            notifyCustomer(r, "Refund added to MediZon Money", "We've collected the packs for return " + r.getReturnNumber()
                    + ". ₹" + toWallet + " is in your MediZon Money now, ready for your next order.");
            return finishRefund(r, false);
        }
        int days = r.getRefundDays() != null ? r.getRefundDays()
                : r.getRefundMode() == null ? settings.get().getBankRefundDays() : r.getRefundMode().days(o.getPaymentMethod(), settings.get());
        r.setRefundDueOn(LocalDate.now().plusDays(days));
        notifyCustomer(r, "Return picked up", "We've collected the packs for return " + r.getReturnNumber() + "."
                + (toWallet.signum() > 0 ? " ₹" + toWallet + " is back in your MediZon Money." : "")
                + " ₹" + r.getPayoutAmount() + " will reach " + (r.getRefundTo() == null ? "you" : r.getRefundTo())
                + " by " + day(r.getRefundDueOn()) + ".");
        return r;
    }

    /** Marks a picked-up return refunded: by staff, or by {@link #refundDue()} when its day comes. */
    @Transactional
    public ReturnRequest refund(Long id) {
        return finishRefund(locked(get(id)), true);
    }

    /**
     * Picked-up returns whose refund day has come are paid out: back through Razorpay for orders paid online, otherwise
     * simulated. One Razorpay can't take right now is tried again on the next run.
     */
    @Transactional
    public int refundDue() {
        int paid = 0;
        for (ReturnRequest r : returns.findByStatusAndRefundDueOnLessThanEqual(ReturnStatus.PICKED_UP, LocalDate.now())) {
            try {
                finishRefund(locked(r), true);
                paid++;
            } catch (BusinessException e) {
                log.warn("Refund for return {} not paid yet: {}", r.getReturnNumber(), e.getMessage());
            }
        }
        return paid;
    }

    private ReturnRequest finishRefund(ReturnRequest r, boolean tell) {
        if (!r.getStatus().canMoveTo(ReturnStatus.REFUNDED)) {
            throw new BusinessException("A return that is " + r.getStatus().getLabel().toLowerCase() + " can't be marked refunded.");
        }
        Order o = r.getOrder();
        // Back to the card, UPI or bank account that paid, through its gateway, before it's marked refunded
        boolean toOriginal = r.getRefundMode() == RefundMode.ORIGINAL || (r.getRefundMode() == null && !o.getPaymentMethod().isOnDelivery());
        if (toOriginal && o.isPaidOnline() && r.getPayoutAmount().signum() > 0 && r.getGatewayRefundId() == null) {
            r.setGatewayRefundId(gateways.get(o.getPaymentGateway()).refund(o.getGatewayOrderId(), o.getGatewayPaymentId(),
                    r.getPayoutAmount().movePointRight(2).longValueExact(),
                    "Return " + r.getReturnNumber()));
        }
        r.setStatus(ReturnStatus.REFUNDED);
        r.setRefundedAt(LocalDateTime.now());
        if (remaining(o).values().stream().allMatch(q -> q == 0)) o.setPaymentStatus(PaymentStatus.REFUNDED);
        if (tell && r.getPayoutAmount().signum() > 0) {
            notifyCustomer(r, "Refund processed", "₹" + r.getPayoutAmount() + " for return " + r.getReturnNumber()
                    + " is refunded" + (r.getRefundTo() == null ? "." : " to " + r.getRefundTo() + ".")
                    + (r.getGatewayRefundId() == null ? "" : " Refund id " + r.getGatewayRefundId() + "."));
        }
        return r;
    }

    /** Staff move a return's pickup to another day, before it's picked up; the customer is told. */
    @Transactional
    public ReturnRequest reschedulePickup(Long id, LocalDate day) {
        ReturnRequest r = get(id);
        if (r.getStatus() != ReturnStatus.REQUESTED && r.getStatus() != ReturnStatus.APPROVED) {
            throw new BusinessException("The pickup can only be moved before the packs are collected.");
        }
        if (day == null || day.isBefore(LocalDate.now())) throw new BusinessException("Choose today or a later day for the pickup.");
        if (day.isAfter(LocalDate.now().plusDays(30))) throw new BusinessException("Choose a pickup day within the next 30 days.");
        if (day.equals(r.getPickupDate())) return r;
        r.setPickupDate(day);
        notifyCustomer(r, "Pickup moved", "The pickup for " + r.getKind().getNoun() + " " + r.getReturnNumber() + " is now on " + day(day) + ".");
        return r;
    }

    private ReturnRequest move(Long id, ReturnStatus next) {
        ReturnRequest r = locked(get(id));
        if (!r.getStatus().canMoveTo(next)) {
            throw new BusinessException("A return that is " + r.getStatus().getLabel().toLowerCase()
                    + " can't be marked " + next.getLabel().toLowerCase() + ".");
        }
        r.setStatus(next);
        return r;
    }

    private void notifyCustomer(ReturnRequest r, String title, String message) {
        notifications.notify(r.getUser(), NotificationType.RETURN_UPDATE, title, message, r.getOrder().getCustomerPath());
    }

    private static String day(LocalDate d) {
        return d.format(DateTimeFormatter.ofPattern("EEE, d MMM", Locale.ENGLISH));
    }

    private String newReturnNumber(ReturnKind kind) {
        return kind.getPrefix() + LocalDate.now().format(DateTimeFormatter.ofPattern("yyMMdd"))
                + String.format("%05d", new Random().nextInt(100_000));
    }
}
