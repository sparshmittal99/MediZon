package com.medizon.payment;

import tools.jackson.databind.JsonNode;
import com.medizon.domain.PaymentMethod;
import com.medizon.service.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Razorpay (razorpay.com). Set {@code RAZORPAY_KEY_ID} and {@code RAZORPAY_KEY_SECRET}; test-mode keys
 * ({@code rzp_test_...}) take test payments and no money moves. {@code RAZORPAY_METHODS} lists what the account takes:
 * cards and net banking by default, since Razorpay only turns UPI on after KYC.
 *
 * <p>Razorpay Checkout hands back a signature of "order id|payment id" made with the key secret; the payment is only
 * trusted once it checks out, and taken (captured) if the account doesn't capture by itself. Refunds go back to the
 * card or account that paid.
 *
 * <p>The browser isn't trusted to come back: it may close or lose its connection right after the customer pays. So the
 * server also learns of payments itself, from Razorpay's webhook ({@code RAZORPAY_WEBHOOK_SECRET}, signed with that
 * secret) and by looking the order up ({@link #findPaid}).
 */
@Slf4j
@Component
public class RazorpayGateway implements PaymentGateway {

    private final String keyId;
    private final String keySecret;
    private final String webhookSecret;
    private final RestClient http;

    @Value("${medizon.payment.razorpay.methods:CARD,NETBANKING}")
    private String methodList;

    public RazorpayGateway(@Value("${medizon.payment.razorpay.key-id:}") String keyId,
                           @Value("${medizon.payment.razorpay.key-secret:}") String keySecret,
                           @Value("${medizon.payment.razorpay.webhook-secret:}") String webhookSecret,
                           @Value("${medizon.payment.razorpay.url:https://api.razorpay.com/v1}") String baseUrl) {
        this.keyId = keyId.trim();
        this.keySecret = keySecret.trim();
        this.webhookSecret = webhookSecret.trim();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(15_000);
        this.http = RestClient.builder().baseUrl(baseUrl).requestFactory(factory)
                .defaultHeaders(h -> h.setBasicAuth(this.keyId, this.keySecret)).build();
    }

    @Override
    public Gateway id() { return Gateway.RAZORPAY; }

    /** Has both keys. */
    @Override
    public boolean isConfigured() { return !keyId.isEmpty() && !keySecret.isEmpty(); }

    @Override
    public List<PaymentMethod> methods() { return methods(methodList == null ? "CARD,NETBANKING" : methodList); }

    /** "UPI, CARD" as methods, in the payment page's order; anything that isn't an online method is left out. */
    static List<PaymentMethod> methods(String list) {
        List<String> names = Arrays.stream(list.split(",")).map(s -> s.trim().toUpperCase()).toList();
        return Arrays.stream(PaymentMethod.online()).filter(m -> names.contains(m.name())).toList();
    }

    /** The public key the browser's checkout opens with. */
    public String getKeyId() { return keyId; }

    /** Razorpay Checkout's name for a method. */
    public static String checkoutMethod(PaymentMethod method) {
        return switch (method) {
            case UPI -> "upi";
            case NETBANKING -> "netbanking";
            default -> "card";
        };
    }

    @Override
    public String createOrder(long paise, String reference) {
        try {
            JsonNode body = http.post().uri("/orders").contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("amount", paise, "currency", "INR", "receipt", reference))
                    .retrieve().body(JsonNode.class);
            String id = body == null ? null : body.path("id").asText(null);
            if (id == null) throw new RestClientException("no order id in Razorpay's reply");
            return id;
        } catch (RestClientException e) {
            log.warn("Razorpay order for {} failed: {}", reference, e.getMessage());
            throw new BusinessException("Online payment isn't available right now. Try again in a few minutes, or pay on delivery.");
        }
    }

    @Override
    public Paid confirm(String orderId, String paymentId, String signature) {
        if (!isGenuine(orderId, paymentId, signature)) {
            log.warn("Payment {} for {} has a bad signature", paymentId, orderId);
            throw new BusinessException("We couldn't confirm that payment. If money left your account, it's returned automatically.");
        }
        JsonNode p = get("/payments/{id}", paymentId);
        if (!orderId.equals(p.path("order_id").asText(null))) throw new BusinessException("That payment doesn't match this order.");
        String status = p.path("status").asText();
        if ("authorized".equals(status)) {
            capture(paymentId, p.path("amount").asLong());   // already captured by Razorpay meanwhile is fine too
        } else if (!"captured".equals(status)) {
            throw new BusinessException("Your payment hasn't gone through, so no order was placed. Please try again.");
        }
        return paid(p);
    }

    /**
     * The order's successful payment: a captured one, else an authorized one, which is captured now (accounts that
     * don't capture by themselves). Payments still pending with the bank, or failed, don't count.
     */
    @Override
    public Optional<Paid> findPaid(String orderId) {
        JsonNode authorized = null;
        for (JsonNode p : get("/orders/{id}/payments", orderId).path("items")) {
            String status = p.path("status").asText();
            if ("captured".equals(status)) return Optional.of(paid(p));
            if ("authorized".equals(status) && authorized == null) authorized = p;
        }
        if (authorized == null) return Optional.empty();
        capture(authorized.path("id").asText(), authorized.path("amount").asLong());
        return Optional.of(paid(authorized));
    }

    @Override
    public List<Paid> paidPayments(String orderId) {
        List<Paid> out = new ArrayList<>();
        get("/orders/{id}/payments", orderId).path("items").forEach(p -> {
            // Authorized but never captured payments are released by Razorpay and the bank on their own
            if ("captured".equals(p.path("status").asText())) out.add(paid(p));
        });
        return out;
    }

    @Override
    public String refund(String orderId, String paymentId, long paise, String reason) {
        // Sent once per reason ("Order MZ… cancelled", "Return R…"): if our side rolled back or restarted after an
        // earlier try reached Razorpay, that refund is found and used instead of paying again
        String earlier = earlierRefund(paymentId, reason);
        if (earlier != null) {
            log.info("Refund for {} ({}) was already made: {}", paymentId, reason, earlier);
            return earlier;
        }
        try {
            JsonNode body = http.post().uri("/payments/{id}/refund", paymentId).contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("amount", paise, "notes", Map.of("reason", reason))).retrieve().body(JsonNode.class);
            String id = body == null ? null : body.path("id").asText(null);
            if (id == null) throw new RestClientException("no refund id in Razorpay's reply");
            log.info("Refunded {} paise of {} ({}): {}", paise, paymentId, reason, id);
            return id;
        } catch (RestClientException e) {
            log.warn("Razorpay refund of {} paise of {} failed: {}", paise, paymentId, e.getMessage());
            throw new BusinessException("The refund couldn't be sent to Razorpay right now. Try again in a few minutes.");
        }
    }

    /** A refund of this payment already made for {@code reason}, not failed; null when there's none. */
    private String earlierRefund(String paymentId, String reason) {
        for (JsonNode r : get("/payments/{id}/refunds", paymentId).path("items")) {
            if (reason.equals(r.path("notes").path("reason").asText(null)) && !"failed".equals(r.path("status").asText())) {
                return r.path("id").asText(null);
            }
        }
        return null;
    }

    /**
     * Takes an authorized payment. Accounts set to capture automatically capture it themselves a moment after it's
     * authorized, often between our status lookup and this call, so Razorpay then refuses with "already been captured".
     * A refused capture is therefore checked once more: a payment that is captured by now is taken, and fine.
     */
    private void capture(String paymentId, long paise) {
        try {
            http.post().uri("/payments/{id}/capture", paymentId).contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("amount", paise, "currency", "INR")).retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            if (isCaptured(paymentId)) {
                log.info("Razorpay had already captured {} by itself", paymentId);
                return;
            }
            log.warn("Razorpay capture of {} failed: {}", paymentId, e.getMessage());
            throw new BusinessException("We couldn't confirm your payment. If money left your account, it's returned automatically.");
        }
    }

    private boolean isCaptured(String paymentId) {
        try {
            return "captured".equals(get("/payments/{id}", paymentId).path("status").asText());
        } catch (BusinessException e) {
            return false;
        }
    }

    private JsonNode get(String uri, String id) {
        try {
            JsonNode body = http.get().uri(uri, id).retrieve().body(JsonNode.class);
            if (body == null) throw new RestClientException("empty reply");
            return body;
        } catch (RestClientException e) {
            log.warn("Razorpay lookup {} {} failed: {}", uri, id, e.getMessage());
            throw new BusinessException("We couldn't reach Razorpay to confirm your payment. Try again in a minute.");
        }
    }

    private static Paid paid(JsonNode p) {
        PaymentMethod method = switch (p.path("method").asText("")) {
            case "upi" -> PaymentMethod.UPI;
            case "card" -> PaymentMethod.CARD;
            case "netbanking" -> PaymentMethod.NETBANKING;
            default -> null;
        };
        return new Paid(p.path("id").asText(), p.path("order_id").asText(null), p.path("amount").asLong(), method);
    }

    /** Razorpay signs "order id|payment id" with the key secret (HMAC-SHA256, hex); anything else is forged. */
    public boolean isGenuine(String orderId, String paymentId, String signature) {
        if (!isConfigured() || orderId == null || paymentId == null || signature == null) return false;
        return MessageDigest.isEqual(sign(orderId + "|" + paymentId).getBytes(StandardCharsets.UTF_8),
                signature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
    }

    /** A webhook secret is set (Razorpay dashboard > Webhooks), so webhooks are taken. */
    public boolean takesWebhooks() { return isConfigured() && !webhookSecret.isEmpty(); }

    /** Razorpay signs a webhook's raw body with the webhook secret (HMAC-SHA256, hex, in X-Razorpay-Signature). */
    public boolean isGenuineWebhook(byte[] body, String signature) {
        if (!takesWebhooks() || body == null || signature == null) return false;
        return MessageDigest.isEqual(hmac(webhookSecret, body).getBytes(StandardCharsets.UTF_8),
                signature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
    }

    String sign(String payload) {
        return hmac(keySecret, payload.getBytes(StandardCharsets.UTF_8));
    }

    private static String hmac(String secret, byte[] payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload));
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }
}
