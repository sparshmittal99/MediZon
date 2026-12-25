package com.medizon.api;

import com.medizon.domain.PaymentMethod;
import com.medizon.domain.User;
import com.medizon.service.CurrentUser;
import com.medizon.service.PaymentService;
import com.medizon.service.UsageLimits;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;

/**
 * "Add money": opens the online payment that adds to MediZon Money. It's then paid and confirmed exactly like a
 * checkout payment, through {@link CheckoutApi}'s confirm, status and UPI calls.
 */
@RestController
@RequestMapping("/api/wallet")
@RequiredArgsConstructor
public class WalletApi {

    private final PaymentService paymentService;
    private final UsageLimits limits;
    private final CurrentUser currentUser;

    public record TopUp(BigDecimal amount, PaymentMethod method) {}

    @PostMapping("/pay")
    public PaymentService.Opened pay(@RequestBody TopUp t) {
        User user = currentUser.get();
        limits.use(UsageLimits.Kind.WALLET_TOP_UP, user.getId());
        return paymentService.openTopUp(user, t.amount(), t.method());
    }
}
