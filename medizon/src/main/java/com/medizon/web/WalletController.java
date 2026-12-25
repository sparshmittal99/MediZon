package com.medizon.web;

import com.medizon.domain.User;
import com.medizon.service.CurrentUser;
import com.medizon.service.PaymentService;
import com.medizon.service.WalletService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/** MediZon Money: the balance, everything paid in and spent, and adding money to it. */
@Controller
@RequiredArgsConstructor
public class WalletController {

    private final WalletService wallet;
    private final PaymentService paymentService;
    private final PaymentOptions paymentOptions;
    private final CurrentUser currentUser;

    /** {@code address}: opened from the payment page of a cart going there, so adding money leads back to it. */
    @GetMapping("/wallet")
    public String wallet(@RequestParam(required = false) Long address, Model model) {
        User user = currentUser.get();
        // Money paid just before the app closed (so the browser never confirmed it) is added now
        List<PaymentService.Placed> recovered = paymentService.recover(user);
        if (!recovered.isEmpty()) model.addAttribute("success", PaymentService.recoveredMessage(recovered));
        model.addAttribute("address", address);
        model.addAttribute("balance", wallet.balance(user));
        model.addAttribute("history", wallet.history(user));
        return "wallet";
    }

    /** "Add money": the amount, then the payment page's online ways to pay (pay on delivery doesn't apply here). */
    @GetMapping("/wallet/add")
    public String add(@RequestParam(required = false) Long address, Model model) {
        model.addAttribute("address", address);
        model.addAttribute("balance", wallet.balance(currentUser.get()));
        model.addAttribute("minTopUp", PaymentService.MIN_TOP_UP);
        model.addAttribute("maxTopUp", PaymentService.MAX_TOP_UP);
        paymentOptions.addTo(model);
        return "wallet-add";
    }
}
