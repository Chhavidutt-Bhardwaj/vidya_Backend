package com.vidya.web.security;

import com.vidya.security.user.PlatformUserDetails;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Authenticates web-page requests from the server-side HTTP session. It is the web
 * counterpart of {@code JwtAuthenticationFilter}; the checks themselves live in
 * {@link WebSessionManager#resolve}.
 *
 * <p><strong>Not a Spring bean on purpose.</strong> A {@code @Component} filter would also be
 * registered as a global servlet filter and would then authenticate {@code /api/**} calls from the
 * session cookie, bypassing the API's JWT-only design. It is created only inside the web
 * security chain ({@link WebSecurityConfig}).
 */
public class WebSessionAuthenticationFilter extends OncePerRequestFilter {

    private final WebSessionManager webSessionManager;

    public WebSessionAuthenticationFilter(WebSessionManager webSessionManager) {
        this.webSessionManager = webSessionManager;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // Static files never need the user; skip the database checks for them.
        String path = pathOf(request);
        return path.startsWith("/vendor/") || path.startsWith("/assets/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        WebSessionManager.Resolution resolution = webSessionManager.resolve(request);

        if (resolution.ended() && isAppPage(request)) {
            response.sendRedirect(request.getContextPath() + "/login?expired");
            return;
        }

        PlatformUserDetails principal = resolution.principal();
        if (principal != null) {
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    principal, null, principal.getAuthorities()));
            SecurityContextHolder.setContext(context);
        }
        filterChain.doFilter(request, response);
    }

    private static boolean isAppPage(HttpServletRequest request) {
        String path = pathOf(request);
        return path.equals("/app") || path.startsWith("/app/");
    }

    private static String pathOf(HttpServletRequest request) {
        return request.getRequestURI().substring(request.getContextPath().length());
    }
}
