package com.vidya.web.auth;

import com.vidya.common.correlation.MdcKeys;
import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.UnauthorizedException;
import com.vidya.security.dto.AuthResponse;
import com.vidya.security.dto.LoginRequest;
import com.vidya.security.dto.PlatformUserResponse;
import com.vidya.security.service.AuthService;
import com.vidya.security.session.service.ClientInfo;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.web.security.WebSessionManager;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.savedrequest.RequestCache;
import org.springframework.security.web.savedrequest.SavedRequest;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.net.URI;

/**
 * Sign-in and sign-out pages for the web UI.
 *
 * <p>Delegates to the existing {@link AuthService}, so the web login gets the same checks as the
 * API login: account lockout after failed attempts, inactive-account rejection, a row in
 * {@code user_session}, login history and the security audit log. The tokens it returns are
 * discarded (never sent to the browser); the web UI is identified only by the server-side session,
 * which {@link WebSessionManager} links to the {@code user_session} row.
 */
@Slf4j
@Controller
@RequiredArgsConstructor
public class WebAuthController {

    static final String LOGIN_VIEW = "auth/login";
    static final String HOME_PATH = "/app";

    private final AuthService authService;
    private final RequestCache webRequestCache;
    private final WebSessionManager webSessionManager;

    @InitBinder("loginForm")
    void trimEmail(WebDataBinder binder) {
        // " user@school.in " should still pass @Email validation.
        binder.registerCustomEditor(String.class, "email", new StringTrimmerEditor(true));
    }

    @GetMapping("/login")
    public String loginPage(@RequestParam(name = "logout", required = false) String logout,
                            @RequestParam(name = "expired", required = false) String expired,
                            Model model) {
        if (currentUser() != null) {
            return "redirect:" + HOME_PATH;
        }
        model.addAttribute("loginForm", new LoginRequest());
        if (logout != null) {
            model.addAttribute("successMessage", "You have been signed out.");
        } else if (expired != null) {
            model.addAttribute("warningMessage", "Your session has ended. Please sign in again.");
        }
        return LOGIN_VIEW;
    }

    @PostMapping("/login")
    public String login(@Valid @ModelAttribute("loginForm") LoginRequest form,
                        BindingResult bindingResult,
                        HttpServletRequest request,
                        HttpServletResponse response,
                        Model model) {
        if (bindingResult.hasErrors()) {
            form.setPassword(null);
            return LOGIN_VIEW;
        }

        AuthResponse auth;
        try {
            auth = authService.login(form, ClientInfo.from(request), MDC.get(MdcKeys.CORRELATION_ID));
        } catch (UnauthorizedException ex) {
            return loginFailed(form, model, "Invalid email or password.");
        } catch (BusinessException ex) {
            // Locked or inactive account. These messages are safe to show.
            return loginFailed(form, model, ex.getMessage());
        } catch (RuntimeException ex) {
            log.error("Web login failed unexpectedly", ex);
            return loginFailed(form, model, "Sign-in is temporarily unavailable. Please try again.");
        }

        PlatformUserResponse user = auth.getUser();
        if (user == null || user.getId() == null || user.getSessionId() == null) {
            log.error("Web login: AuthService returned no user or session id");
            return loginFailed(form, model, "Sign-in is temporarily unavailable. Please try again.");
        }

        String target = returnPath(request, response);
        webSessionManager.bind(request, user);
        return "redirect:" + target;
    }

    @PostMapping("/logout")
    public String logout(HttpServletRequest request) {
        // Ends the linked user_session row, then destroys the HTTP session.
        webSessionManager.end(request, currentUser());
        SecurityContextHolder.clearContext();
        return "redirect:/login?logout";
    }

    private String loginFailed(LoginRequest form, Model model, String message) {
        form.setPassword(null);
        model.addAttribute("errorMessage", message);
        return LOGIN_VIEW;
    }

    /**
     * The {@code /app} page the user asked for before being sent to login, or {@code /app}.
     * Only paths inside {@code /app} are accepted, so this can never redirect off-site.
     */
    private String returnPath(HttpServletRequest request, HttpServletResponse response) {
        SavedRequest saved = webRequestCache.getRequest(request, response);
        if (saved == null) {
            return HOME_PATH;
        }
        try {
            URI uri = URI.create(saved.getRedirectUrl()).normalize();
            String contextPath = request.getContextPath();
            String path = uri.getRawPath();
            if (path == null || !path.startsWith(contextPath)) {
                return HOME_PATH;
            }
            path = path.substring(contextPath.length());
            if (!path.equals(HOME_PATH) && !path.startsWith(HOME_PATH + "/")) {
                return HOME_PATH;
            }
            return uri.getRawQuery() == null ? path : path + "?" + uri.getRawQuery();
        } catch (IllegalArgumentException ex) {
            return HOME_PATH;
        }
    }

    private static PlatformUserDetails currentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof PlatformUserDetails user
                ? user : null;
    }
}
