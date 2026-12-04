package com.medizon.payment;

import com.medizon.domain.Order;
import com.medizon.domain.PaymentMethod;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

class RazorpayGatewayTest {

    private final RazorpayGateway gateway = new RazorpayGateway("rzp_test_key", "test_secret", "", "http://localhost:1");

    /** What Razorpay sends: HMAC-SHA256 of "order id|payment id" with the key secret, in hex. */
    private static String razorpaySignature(String orderId, String paymentId, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal((orderId + "|" + paymentId).getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void trustsOnlyRazorpaysSignature() throws Exception {
        String good = razorpaySignature("order_ABC", "pay_XYZ", "test_secret");
        assertThat(gateway.isGenuine("order_ABC", "pay_XYZ", good)).isTrue();
        assertThat(gateway.isGenuine("order_ABC", "pay_XYZ", good.toUpperCase())).isTrue();
        // Another payment, another order, someone else's secret, or nothing at all
        assertThat(gateway.isGenuine("order_ABC", "pay_OTHER", good)).isFalse();
        assertThat(gateway.isGenuine("order_OTHER", "pay_XYZ", good)).isFalse();
        assertThat(gateway.isGenuine("order_ABC", "pay_XYZ", razorpaySignature("order_ABC", "pay_XYZ", "guess"))).isFalse();
        assertThat(gateway.isGenuine("order_ABC", "pay_XYZ", null)).isFalse();
    }

    @Test
    void trustsOnlyWebhooksSignedWithTheWebhookSecret() throws Exception {
        RazorpayGateway hooked = new RazorpayGateway("rzp_test_key", "test_secret", "hook_secret", "http://localhost:1");
        byte[] body = "{\"event\":\"payment.captured\"}".getBytes(StandardCharsets.UTF_8);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("hook_secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String good = HexFormat.of().formatHex(mac.doFinal(body));
        assertThat(hooked.takesWebhooks()).isTrue();
        assertThat(hooked.isGenuineWebhook(body, good)).isTrue();
        // A changed body, the API key secret instead, or no signature
        assertThat(hooked.isGenuineWebhook("{\"event\":\"order.paid\"}".getBytes(StandardCharsets.UTF_8), good)).isFalse();
        assertThat(hooked.isGenuineWebhook(body, razorpaySignature("a", "b", "test_secret"))).isFalse();
        assertThat(hooked.isGenuineWebhook(body, null)).isFalse();
        // Without a webhook secret no webhook is taken
        assertThat(gateway.takesWebhooks()).isFalse();
        assertThat(gateway.isGenuineWebhook(body, good)).isFalse();
    }

    @Test
    void withoutKeysNothingIsGenuine() throws Exception {
        RazorpayGateway off = new RazorpayGateway("", "", "", "http://localhost:1");
        assertThat(off.isConfigured()).isFalse();
        assertThat(off.isGenuine("order_ABC", "pay_XYZ", razorpaySignature("order_ABC", "pay_XYZ", "any secret"))).isFalse();
    }

    @Test
    void onlyUpiAndCardsGoThroughRazorpay() {
        assertThat(PaymentMethod.UPI.isOnline()).isTrue();
        assertThat(PaymentMethod.CARD.isOnline()).isTrue();
        assertThat(PaymentMethod.NETBANKING.isOnline()).isTrue();
        assertThat(PaymentMethod.COD.isOnline()).isFalse();
        assertThat(PaymentMethod.WALLET.isOnline()).isFalse();
        assertThat(PaymentMethod.online()).containsExactly(PaymentMethod.UPI, PaymentMethod.CARD, PaymentMethod.NETBANKING);
        assertThat(RazorpayGateway.checkoutMethod(PaymentMethod.NETBANKING)).isEqualTo("netbanking");
    }

    @Test
    void eachGatewayOffersOnlyTheMethodsItsAccountTakes() {
        // Razorpay without KYC: cards and net banking; anything that isn't an online method is ignored
        assertThat(RazorpayGateway.methods("CARD, netbanking")).containsExactly(PaymentMethod.CARD, PaymentMethod.NETBANKING);
        assertThat(RazorpayGateway.methods("NETBANKING,UPI,COD")).containsExactly(PaymentMethod.UPI, PaymentMethod.NETBANKING);
        assertThat(new RazorpayGateway("k", "s", "", "http://localhost:1").methods()).containsExactly(PaymentMethod.CARD, PaymentMethod.NETBANKING);
    }

    @Test
    void refundsGoBackOnlyForOrdersPaidOnline() {
        Order o = new Order();
        assertThat(o.isPaidOnline()).isFalse();
        o.setGatewayPaymentId("pay_XYZ");
        assertThat(o.isPaidOnline()).isTrue();
    }

    @Test
    void upiGoesToMediZonUpiUntilRazorpayTakesIt() {
        PaymentGateways gateways = new PaymentGateways(java.util.List.of(new RazorpayGateway("k", "s", "", "http://localhost:1"), new MediZonUpiGateway()));
        assertThat(gateways.forMethod(PaymentMethod.UPI).orElseThrow().id()).isEqualTo(Gateway.MEDIZON_UPI);
        assertThat(gateways.forMethod(PaymentMethod.CARD).orElseThrow().id()).isEqualTo(Gateway.RAZORPAY);
        assertThat(gateways.onlineMethods()).containsExactly(PaymentMethod.UPI, PaymentMethod.CARD, PaymentMethod.NETBANKING);
        // Without Razorpay's keys only UPI is offered online
        PaymentGateways upiOnly = new PaymentGateways(java.util.List.of(new RazorpayGateway("", "", "", "http://localhost:1"), new MediZonUpiGateway()));
        assertThat(upiOnly.onlineMethods()).containsExactly(PaymentMethod.UPI);
    }

    /**
     * A fake Razorpay: the order's payment lists as authorized, the capture is refused with 400, and the payment then
     * reads as {@code statusAfter}. That's what auto-capture accounts see when Razorpay captures in between.
     */
    private static com.sun.net.httpserver.HttpServer fakeRazorpay(String statusAfter) throws java.io.IOException {
        String authorized = "{\"id\":\"pay_X\",\"order_id\":\"order_X\",\"amount\":49900,\"method\":\"upi\",\"status\":\"authorized\"}";
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            int code = 200;
            String body;
            if (path.equals("/orders/order_X/payments")) {
                body = "{\"items\":[" + authorized + "]}";
            } else if (path.equals("/payments/pay_X/capture")) {
                code = 400;
                body = "{\"error\":{\"code\":\"BAD_REQUEST_ERROR\",\"description\":\"This payment has already been captured\"}}";
            } else if (path.equals("/payments/pay_X")) {
                body = authorized.replace("authorized", statusAfter);
            } else {
                code = 404;
                body = "{}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return server;
    }

    @Test
    void aPaymentRazorpayCapturedByItselfMeanwhileIsPaid() throws Exception {
        com.sun.net.httpserver.HttpServer server = fakeRazorpay("captured");
        try {
            RazorpayGateway razorpay = new RazorpayGateway("rzp_test_key", "test_secret", "",
                    "http://127.0.0.1:" + server.getAddress().getPort());
            // The webhook's path (yesterday's 503) and the browser's path
            assertThat(razorpay.findPaid("order_X")).hasValueSatisfying(p -> assertThat(p.amountPaise()).isEqualTo(49900));
            assertThat(razorpay.confirm("order_X", "pay_X", razorpaySignature("order_X", "pay_X", "test_secret")).amountPaise())
                    .isEqualTo(49900);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aRefundAlreadyMadeForTheSameReasonIsntMadeAgain() throws Exception {
        java.util.concurrent.atomic.AtomicInteger created = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body;
            if (path.equals("/payments/pay_X/refunds")) {
                // An earlier try reached Razorpay, then our side rolled back or restarted
                body = "{\"items\":[{\"id\":\"rfnd_OLD\",\"amount\":40000,\"status\":\"processed\",\"notes\":{\"reason\":\"Return R1\"}},"
                        + "{\"id\":\"rfnd_FAILED\",\"amount\":10000,\"status\":\"failed\",\"notes\":{\"reason\":\"Return R2\"}}]}";
            } else if (path.equals("/payments/pay_X/refund")) {
                created.incrementAndGet();
                body = "{\"id\":\"rfnd_NEW\"}";
            } else {
                body = "{}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            RazorpayGateway razorpay = new RazorpayGateway("rzp_test_key", "test_secret", "",
                    "http://127.0.0.1:" + server.getAddress().getPort());
            assertThat(razorpay.refund("order_X", "pay_X", 40000, "Return R1")).isEqualTo("rfnd_OLD");
            assertThat(created.get()).isZero();                                  // not paid out a second time
            assertThat(razorpay.refund("order_X", "pay_X", 10000, "Return R2")).isEqualTo("rfnd_NEW");   // a failed one is tried again
            assertThat(razorpay.refund("order_X", "pay_X", 5000, "Return R3")).isEqualTo("rfnd_NEW");    // a new reason is a new refund
            assertThat(created.get()).isEqualTo(2);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aCaptureThatReallyFailedStillFails() throws Exception {
        com.sun.net.httpserver.HttpServer server = fakeRazorpay("authorized");
        try {
            RazorpayGateway razorpay = new RazorpayGateway("rzp_test_key", "test_secret", "",
                    "http://127.0.0.1:" + server.getAddress().getPort());
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> razorpay.findPaid("order_X"))
                    .isInstanceOf(com.medizon.service.BusinessException.class);
        } finally {
            server.stop(0);
        }
    }
}
