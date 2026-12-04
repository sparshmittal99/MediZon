package com.medizon.api;

import com.medizon.service.CurrentUser;
import com.medizon.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Step one of the change-password screen: checks the current password before the new one is asked for. The change
 * itself (AccountController) checks it again. After five wrong tries the check pauses for five minutes.
 */
@RestController
@RequestMapping("/api/account")
@RequiredArgsConstructor
public class AccountApi {


    private final UserService userService;
    private final CurrentUser currentUser;
    private final com.medizon.config.LoginThrottle throttle;

    public record VerifyRequest(String password) {}

    /**
     * Counted per account (LoginThrottle), not per session: a fresh session (dropping the cookie and signing back in
     * with "Keep me signed in") would otherwise start the count again.
     */
    @PostMapping("/verify-password")
    public ResponseEntity<Map<String, Object>> verify(@RequestBody VerifyRequest req, HttpServletRequest request) {
        String email = currentUser.get().getEmail();
        if (!throttle.tryCode(com.medizon.web.AccountController.CURRENT_PASSWORD, email, request.getRemoteAddr())) {
            return ResponseEntity.status(429).body(Map.of("error", "Too many wrong tries. Wait a few minutes and try again."));
        }
        if (userService.checkPassword(currentUser.get(), req.password())) {
            throttle.codeSucceeded(com.medizon.web.AccountController.CURRENT_PASSWORD, email);
            return ResponseEntity.ok(Map.of("ok", true));
        }
        return ResponseEntity.badRequest().body(Map.of("error", "That isn't your current password."));
    }
}
