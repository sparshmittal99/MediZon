package com.medizon.web;

import com.medizon.domain.PaymentMethod;
import com.medizon.service.OrderSettingsService;
import com.medizon.service.PaymentService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.ui.Model;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The ways to pay online and their charges, for the pages that take a payment: checkout's and "Add money". */
@Component
@RequiredArgsConstructor
public class PaymentOptions {

    private final PaymentService paymentService;
    private final OrderSettingsService orderSettings;

    public void addTo(Model model) {
        List<PaymentMethod> online = paymentService.onlineMethods();
        model.addAttribute("onlineMethods", online);
        // What each way to pay adds (GST included), and how it's shown beside it: "Free", "₹10 + GST"
        Map<String, BigDecimal> fees = new LinkedHashMap<>();
        Map<String, String> feeLabels = new LinkedHashMap<>();
        for (PaymentMethod m : List.of(PaymentMethod.UPI, PaymentMethod.CARD, PaymentMethod.NETBANKING, PaymentMethod.COD)) {
            fees.put(m.name(), orderSettings.paymentCharge(m).amount());
            feeLabels.put(m.name(), orderSettings.paymentFeeLabel(m));
        }
        model.addAttribute("paymentFees", fees);
        model.addAttribute("paymentFeeLabels", feeLabels);
        model.addAttribute("upiTestMode", paymentService.isUpiTestMode());
        // Razorpay's script only when it takes something: cards, net banking, or UPI once it does UPI
        boolean razorpayUpi = online.contains(PaymentMethod.UPI) && !paymentService.isUpiTestMode();
        model.addAttribute("razorpayOn", razorpayUpi || online.stream().anyMatch(m -> m != PaymentMethod.UPI));
    }
}
