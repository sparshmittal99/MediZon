package com.medizon.web;

import com.medizon.service.BusinessException;
import com.medizon.service.EmailVerificationService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.Map;

/**
 * After registering (or signing in to an account still waiting): the 6-digit code sent to the email. Uses the
 * password reset's code page (auth/verify-code with {@code purpose} "verify") and its resend button.
 */
@Slf4j
@Controller
@RequiredArgsConstructor
public class EmailVerificationController {

    private static final String SENT = "A new 6-digit verification code has been sent.";

    private final EmailVerificationService verification;

    @GetMapping("/verify-email")
    public String form(@RequestParam(required = false) String email, Authentication auth, Model model) {
        if (auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken)) return "redirect:/";
        if (email == null || email.isBlank()) return "redirect:/register";
        return page(model, email.trim(), null);
    }

    @PostMapping("/verify-email")
    public String verify(@RequestParam String email, @RequestParam String code, HttpServletRequest request,
                         RedirectAttributes ra, Model model) {
        try {
            jakarta.servlet.http.HttpSession session = request.getSession();
            verification.verify(email, code, request.getRemoteAddr(),
                    (EmailVerificationService.Signup) session.getAttribute(EmailVerificationService.SIGNUP));
            session.removeAttribute(EmailVerificationService.SIGNUP);
        } catch (BusinessException e) {
            return page(model, email.trim(), e.getMessage());
        }
        ra.addFlashAttribute("success", "Email verified. Sign in to continue.");
        return "redirect:/login";
    }

    /** The resend button's fallback when the API can't be reached. */
    @PostMapping("/verify-email/resend")
    public String resend(@RequestParam String email, HttpServletRequest request, RedirectAttributes ra) {
        resendQuietly(email, request.getRemoteAddr());
        ra.addFlashAttribute("codeSent", true);
        ra.addAttribute("email", email == null ? "" : email.trim());
        return "redirect:/verify-email";
    }

    /** The resend button (password-reset.js). The same answer whether or not the email has an account waiting. */
    @PostMapping("/api/auth/resend-verification")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> apiResend(@RequestBody(required = false) Map<String, String> body,
                                                         HttpServletRequest request) {
        String email = body == null ? null : body.get("email");
        if (email == null || email.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "Email address is required."));
        }
        resendQuietly(email, request.getRemoteAddr());
        return ResponseEntity.ok(Map.of("success", true, "message", SENT));
    }

    private void resendQuietly(String email, String ip) {
        try {
            verification.resend(email, ip);
        } catch (RuntimeException e) {
            log.error("Couldn't resend the email verification code", e);
        }
    }

    private String page(Model model, String email, String error) {
        model.addAttribute("purpose", "verify");
        model.addAttribute("email", email);
        model.addAttribute("cooldownSeconds", EmailVerificationService.RESEND_COOLDOWN_SECONDS);
        if (error != null) model.addAttribute("error", error);
        return "auth/verify-code";
    }
}
