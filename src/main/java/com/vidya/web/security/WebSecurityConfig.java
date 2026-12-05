package com.vidya.web.security;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.savedrequest.RequestCache;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import java.util.Arrays;

/**
 * Security for the server-rendered web UI (Thymeleaf), kept apart from the REST API.
 *
 * <p>Two chains run side by side:
 * <ul>
 *   <li><strong>This chain (order 1)</strong> handles only {@code /login}, {@code /logout},
 *       {@code /app/**} and the UI's static files. It uses a server-side session cookie with CSRF
 *       protection.</li>
 *   <li><strong>{@code com.vidya.security.config.SecurityConfig}</strong> (unchanged, lowest order)
 *       handles everything else, including {@code /api/**}, with stateless JWT. It never
 *       accepts the session cookie.</li>
 * </ul>
 *
 * <p>Login reuses {@code AuthService.login}, so lockout, login history and the {@code user_session}
 * row all work the same as for the API. See {@code com.vidya.web.auth.WebAuthController}.
 */
@Configuration
public class WebSecurityConfig {

    /** URL patterns owned by the web chain. Everything else stays with the API chain. */
    static final String[] WEB_PATHS = {"/login", "/logout", "/app", "/app/**", "/vendor/**", "/assets/**"};

    /**
     * The servlet container's error dispatch ({@code /error}) for a failed web page. Without this the
     * error dispatch would fall to the API chain, which requires a JWT and answers with JSON 401.
     * Only errors of web pages ({@code /app}, {@code /login}, {@code /logout}) are claimed; API errors
     * keep going to the API chain exactly as before.
     */
    static final RequestMatcher WEB_ERROR_DISPATCH = WebSecurityConfig::isWebPageErrorDispatch;

    public static boolean isWebPageErrorDispatch(HttpServletRequest request) {
        if (request.getDispatcherType() != DispatcherType.ERROR) {
            return false;
        }
        Object uri = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
        if (!(uri instanceof String original)) {
            return false;
        }
        String path = original.startsWith(request.getContextPath())
                ? original.substring(request.getContextPath().length()) : original;
        return path.equals("/login") || path.equals("/logout") || path.equals("/app") || path.startsWith("/app/");
    }

    static RequestMatcher webChainMatcher() {
        RequestMatcher[] matchers = Arrays.copyOf(
                Arrays.stream(WEB_PATHS).map(p -> PathPatternRequestMatcher.withDefaults().matcher(p))
                        .toArray(RequestMatcher[]::new),
                WEB_PATHS.length + 1);
        matchers[WEB_PATHS.length] = WEB_ERROR_DISPATCH;
        return new OrRequestMatcher(matchers);
    }

    /**
     * No inline scripts or inline styles allowed, and nothing loaded from other sites.
     * Bootstrap is self-hosted under {@code /vendor}.
     */
    static final String CONTENT_SECURITY_POLICY = String.join(" ",
            "default-src 'self';",
            "script-src 'self';",
            "style-src 'self';",
            "img-src 'self' data:;",
            "font-src 'self' data:;",
            "connect-src 'self';",
            "form-action 'self';",
            "base-uri 'self';",
            "object-src 'none';",
            "frame-ancestors 'none';");

    /**
     * Remembers the page a signed-out user tried to open, so login can send them back to it.
     * The {@code ?continue} marker is turned off so the return URL stays clean.
     */
    @Bean
    public RequestCache webRequestCache() {
        HttpSessionRequestCache cache = new HttpSessionRequestCache();
        cache.setMatchingRequestParameterName(null);
        return cache;
    }

    @Bean
    @Order(1)
    public SecurityFilterChain webSecurityFilterChain(HttpSecurity http,
                                                      WebSessionManager webSessionManager,
                                                      RequestCache webRequestCache) throws Exception {
        http
                .securityMatcher(webChainMatcher())
                // The user is rebuilt from the session on every request by WebSessionAuthenticationFilter,
                // so the SecurityContext itself is never written into the session.
                .securityContext(context -> context
                        .securityContextRepository(new RequestAttributeSecurityContextRepository()))
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED)
                        // Spring's own fixation/CSRF rotation would fire on EVERY request here (the user
                        // is rebuilt per request, so each one looks like a fresh login) and break parallel
                        // requests and multiple tabs. WebSessionManager.bind() already replaces the session
                        // (and with it the CSRF token) exactly once, at login.
                        .sessionAuthenticationStrategy(new NullAuthenticatedSessionStrategy()))
                // CSRF on (default: token kept in the HTTP session). Thymeleaf adds the hidden
                // _csrf field to every <form th:action="..." method="post"> automatically.
                .csrf(csrf -> {})
                .requestCache(cache -> cache.requestCache(webRequestCache))
                // Login and logout are handled by WebAuthController so they can reuse AuthService.
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .addFilterBefore(new WebSessionAuthenticationFilter(webSessionManager),
                        AnonymousAuthenticationFilter.class)
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(new LoginUrlAuthenticationEntryPoint("/login"))
                        .accessDeniedHandler((request, response, denied) -> {
                            if (denied instanceof CsrfException) {
                                // Usually a login form left open after the session timed out.
                                response.sendRedirect(request.getContextPath() + "/login?expired");
                            } else {
                                // Rendered as the web 403 page (templates/error/403.html) via /error.
                                response.sendError(403);
                            }
                        }))
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY))
                        .frameOptions(HeadersConfigurer.FrameOptionsConfig::deny)
                        .referrerPolicy(referrer -> referrer
                                .policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.SAME_ORIGIN))
                        .httpStrictTransportSecurity(hsts -> hsts
                                .includeSubDomains(true).maxAgeInSeconds(31536000)))
                .authorizeHttpRequests(auth -> auth
                        // The error page itself: shows no user data, and the original request was
                        // already checked before it failed.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/vendor/**", "/assets/**").permitAll()
                        .requestMatchers("/login", "/logout").permitAll()
                        .anyRequest().authenticated());

        return http.build();
    }
}
