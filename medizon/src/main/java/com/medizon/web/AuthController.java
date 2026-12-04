package com.medizon.web;

import com.medizon.config.GoogleIdTokens;
import com.medizon.dto.RegisterForm;
import com.medizon.domain.User;
import com.medizon.service.BusinessException;
import com.medizon.service.EmailVerificationService;
import com.medizon.service.UserService;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequiredArgsConstructor
public class AuthController {

    private final UserService userService;
    private final EmailVerificationService emailVerification;
    private final ObjectProvider<ClientRegistrationRepository> google;
    private final GoogleIdTokens googleIdTokens;

    /** The Google button on the sign-in and create-account pages (shown once Google sign-in is set up). */
    @ModelAttribute
    public void googleButton(Model model, HttpSession session) {
        GoogleSignInController.addTo(model, session, google.getIfAvailable() != null, googleIdTokens);
    }

    /**
     * Someone already signed in (back button after signing in, an old tab, a bookmark) goes to their home page
     * instead of a sign-in form under a "Hello, name" header.
     */
    @GetMapping("/login")
    public String login(Authentication auth) {
        return signedIn(auth) ? home(auth) : "auth/login";
    }

    @GetMapping("/register")
    public String registerForm(Authentication auth, Model model) {
        if (signedIn(auth)) return home(auth);
        model.addAttribute("form", new RegisterForm());
        return "auth/register";
    }

    @PostMapping("/register")
    public String register(@Valid @ModelAttribute("form") RegisterForm form, BindingResult result, RedirectAttributes ra,
                           jakarta.servlet.http.HttpServletRequest request) {
        if (result.hasErrors()) return "auth/register";
        User user;
        try {
            user = userService.register(form);
        } catch (BusinessException e) {
            result.rejectValue("email", "exists", e.getMessage());
            return "auth/register";
        }
        // The account works once the code sent to its email is entered on this browser (EmailVerificationController)
        request.getSession().setAttribute(EmailVerificationService.SIGNUP, emailVerification.registered(
                user.getEmail(), form.getFullName(), form.getPhone(), form.getPassword()));
        emailVerification.sendCode(user, request.getRemoteAddr());
        ra.addFlashAttribute("codeSent", true);
        ra.addAttribute("email", user.getEmail());
        return "redirect:/verify-email";
    }

    private static boolean signedIn(Authentication auth) {
        return auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
    }

    /** Staff land on the back office, customers on the shop, as after signing in. */
    private static String home(Authentication auth) {
        boolean staff = auth.getAuthorities().stream().anyMatch(a -> "ROLE_STAFF".equals(a.getAuthority()));
        return staff ? "redirect:/admin" : "redirect:/";
    }
}
