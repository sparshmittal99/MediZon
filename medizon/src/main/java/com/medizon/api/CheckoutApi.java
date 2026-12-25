package com.medizon.api;

import com.medizon.domain.PaymentMethod;
import com.medizon.service.CurrentUser;
import com.medizon.service.PaymentService;
import com.medizon.web.OrderController;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * The payment page's calls. Online: {@code /pay} opens a payment with the gateway that takes the method, then
 * {@code /pay/confirm} (Razorpay) or {@code /upi/approve} (MediZon UPI) places the orders once it's paid, and
 * {@code /pay/status} finds out when the browser couldn't hear back. Pay on delivery and MediZon Money: {@code /place}.
 * Each answers where to go next. Adding money to MediZon Money opens in {@link WalletApi} and is confirmed here too.
 */
@RestController
@RequestMapping("/api/checkout")
@RequiredArgsConstructor
public class CheckoutApi {

    private final PaymentService paymentService;
    private final com.medizon.service.UsageLimits limits;
    private final CurrentUser currentUser;

    /** What the customer chose on the payment page. */
    public record Choice(Long addressId, PaymentMethod method, boolean useWallet) {}

    /** What Razorpay Checkout hands back after a successful payment. */
    public record Paid(String orderId, String paymentId, String signature) {}

    /** A UPI ID to check, or a MediZon UPI request approved from it (no UPI ID when paid from a UPI app picked on the page). */
    public record Upi(String orderId, String upiId) {}

    @PostMapping("/pay")
    public PaymentService.Opened pay(@RequestBody Choice c, HttpSession session) {
        // Each opens a Razorpay order and holds the cart's stock for ten minutes: repeated, it would keep stock from others
        limits.use(com.medizon.service.UsageLimits.Kind.CHECKOUT_PAYMENT, currentUser.get().getId());
        return paymentService.open(currentUser.get(), c.addressId(), c.method(), c.useWallet(), coupon(session));
    }

    @PostMapping("/pay/confirm")
    public PaymentService.Placed confirm(@RequestBody Paid p, HttpSession session) {
        return placed(paymentService.confirm(currentUser.get(), p.orderId(), p.paymentId(), p.signature()), session);
    }

    /**
     * Where a payment stands, checked with the gateway if it isn't confirmed yet: asked when the browser couldn't
     * confirm it itself (the connection dropped, or the gateway's window closed after paying).
     */
    @PostMapping("/pay/status")
    public PaymentService.Check status(@RequestBody Paid p, HttpSession session) {
        PaymentService.Check c = paymentService.check(currentUser.get(), p.orderId());
        if (c.placed() != null) placed(c.placed(), session);
        return c;
    }

    /** Checks a UPI ID before paying: {@code {upiId, name}}, the name being who it belongs to. */
    @PostMapping("/upi/verify")
    public Map<String, String> verifyUpi(@RequestBody Upi u) {
        String upiId = u.upiId() == null ? "" : u.upiId().trim();
        return Map.of("upiId", upiId, "name", paymentService.verifyUpiId(currentUser.get(), upiId));
    }

    @PostMapping("/upi/approve")
    public PaymentService.Placed approveUpi(@RequestBody Upi u, HttpSession session) {
        return placed(paymentService.approveUpi(currentUser.get(), u.orderId(), u.upiId()), session);
    }

    @PostMapping("/place")
    public PaymentService.Placed place(@RequestBody Choice c, HttpSession session) {
        return placed(paymentService.placeWithoutGateway(currentUser.get(), c.addressId(), c.method(), c.useWallet(), coupon(session)), session);
    }

    private static PaymentService.Placed placed(PaymentService.Placed placed, HttpSession session) {
        // Money added to MediZon Money places no order: the promo stays with the cart
        if (!placed.orderNumbers().isEmpty()) session.removeAttribute(OrderController.COUPON);
        return placed;
    }

    private static String coupon(HttpSession session) { return (String) session.getAttribute(OrderController.COUPON); }
}
