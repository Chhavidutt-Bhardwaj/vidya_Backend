package com.vidya.web.security;

import com.vidya.common.correlation.MdcKeys;
import com.vidya.security.dto.PlatformUserResponse;
import com.vidya.security.service.AuthService;
import com.vidya.security.service.PlatformUserDetailsService;
import com.vidya.security.session.service.ClientInfo;
import com.vidya.security.session.service.SessionService;
import com.vidya.security.user.PlatformUserDetails;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * The one place that links a web HTTP session to its {@code user_session} database row.
 *
 * <p>An HTTP session (kept in Redis) and a {@code user_session} row are separate things; creating one
 * does not create or update the other. This class manages the link explicitly:
 *
 * <table>
 *   <caption>HTTP session ↔ user_session lifecycle</caption>
 *   <tr><th>Event</th><th>HTTP session</th><th>user_session row</th></tr>
 *   <tr><td>Login ({@link #bind})</td>
 *       <td>Old one destroyed, new one created; stores {@code user_session.id}, user id, email.
 *           Idle timeout set to {@code vidya.web.session.idle-timeout}.</td>
 *       <td>Opened by {@code AuthService.login}. {@code expires_at} cut from the refresh-token
 *           lifetime (7 days) to the web idle timeout.</td></tr>
 *   <tr><td>Each request ({@link #resolve})</td>
 *       <td>Destroyed if the row is no longer ACTIVE.</td>
 *       <td>Must be ACTIVE and owned by the user; {@code last_seen_at} touched;
 *           {@code expires_at} slid forward (at most every {@link #EXTEND_EVERY}).</td></tr>
 *   <tr><td>Logout ({@link #end})</td>
 *       <td>Destroyed.</td>
 *       <td>Ended as LOGGED_OUT by {@code AuthService.logout}.</td></tr>
 *   <tr><td>Revoked elsewhere (sessions API, admin, lockout, session limit)</td>
 *       <td>Destroyed on its next request.</td>
 *       <td>Already ended.</td></tr>
 *   <tr><td>Browser closed / user idle</td>
 *       <td>Expires in Redis after the idle timeout.</td>
 *       <td>Expires on its own soon after ({@code expires_at} was kept in step).</td></tr>
 * </table>
 *
 * <p>No JWT is ever given to the browser or kept in the session.
 */
@Slf4j
@Component
public class WebSessionManager {

    /** Throttle for sliding {@code user_session.expires_at}, so most requests cause no extra write. */
    static final Duration EXTEND_EVERY = Duration.ofMinutes(5);

    /** When {@code user_session.expires_at} was last moved (epoch millis, {@link Long}). */
    static final String EXPIRY_EXTENDED_AT = "vidya.web.expiryExtendedAt";

    private final AuthService authService;
    private final SessionService sessionService;
    private final PlatformUserDetailsService userDetailsService;
    private final Duration idleTimeout;

    public WebSessionManager(AuthService authService,
                             SessionService sessionService,
                             PlatformUserDetailsService userDetailsService,
                             @Value("${vidya.web.session.idle-timeout:PT60M}") Duration idleTimeout) {
        this.authService = authService;
        this.sessionService = sessionService;
        this.userDetailsService = userDetailsService;
        this.idleTimeout = idleTimeout;
    }

    /**
     * Called right after a successful {@code AuthService.login}. Replaces any pre-login HTTP
     * session (prevents session fixation and rotates the CSRF token) and links the new one to the
     * {@code user_session} row the login opened.
     */
    public void bind(HttpServletRequest request, PlatformUserResponse user) {
        HttpSession old = request.getSession(false);
        if (old != null) {
            old.invalidate();
        }
        HttpSession session = request.getSession(true);
        session.setMaxInactiveInterval((int) idleTimeout.toSeconds());
        session.setAttribute(WebSessionAttributes.USER_ID, user.getId());
        session.setAttribute(WebSessionAttributes.EMAIL, user.getEmail());
        session.setAttribute(WebSessionAttributes.SESSION_ID, user.getSessionId());

        extendDatabaseExpiry(session, user.getSessionId());
        log.info("Web session bound to user_session [{}] for user [{}]", user.getSessionId(), user.getId());
    }

    /**
     * Returns the signed-in user for this request, or {@code null} if there is none.
     * When the HTTP session points at a {@code user_session} row that is no longer usable, the HTTP
     * session is destroyed and {@link Resolution#ended()} is true.
     */
    public Resolution resolve(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            return Resolution.ANONYMOUS;
        }
        UUID userId = attribute(session, WebSessionAttributes.USER_ID, UUID.class);
        UUID sessionId = attribute(session, WebSessionAttributes.SESSION_ID, UUID.class);
        String email = attribute(session, WebSessionAttributes.EMAIL, String.class);
        if (userId == null || sessionId == null || email == null) {
            return Resolution.ANONYMOUS;
        }

        PlatformUserDetails principal = loadIfActive(userId, email, sessionId);
        if (principal == null) {
            invalidateQuietly(session);
            return Resolution.ENDED;
        }
        extendDatabaseExpiryIfDue(session, sessionId);
        return new Resolution(principal, false);
    }

    /**
     * Logout: ends the {@code user_session} row through {@code AuthService.logout} (which reads the
     * row id from the current principal), then destroys the HTTP session.
     *
     * @param principal the signed-in user, or {@code null} if the session had already ended
     */
    public void end(HttpServletRequest request, PlatformUserDetails principal) {
        if (principal != null && principal.getSessionId() != null) {
            try {
                authService.logout(null, ClientInfo.from(request), MDC.get(MdcKeys.CORRELATION_ID));
                log.info("Web logout ended user_session [{}] for user [{}]",
                        principal.getSessionId(), principal.getUserId());
            } catch (RuntimeException ex) {
                log.warn("Web logout: could not end user_session [{}]: {}", principal.getSessionId(), ex.getMessage());
            }
        }
        HttpSession session = request.getSession(false);
        if (session != null) {
            invalidateQuietly(session);
        }
    }

    public Duration getIdleTimeout() {
        return idleTimeout;
    }

    // ------------------------------------------------------------------------------------------

    private PlatformUserDetails loadIfActive(UUID userId, String email, UUID sessionId) {
        if (!sessionService.validateAndTouch(sessionId, userId)) {
            log.debug("Web session rejected: user_session [{}] is not active", sessionId);
            return null;
        }
        try {
            PlatformUserDetails principal = userDetailsService.loadPrincipal(email, sessionId);
            if (!userId.equals(principal.getUserId())
                    || !principal.isEnabled() || !principal.isAccountNonLocked()) {
                log.warn("Web session rejected for user [{}]: account mismatch, disabled or locked", userId);
                return null;
            }
            return principal;
        } catch (UsernameNotFoundException ex) {
            log.warn("Web session rejected: user [{}] no longer exists", userId);
            return null;
        }
    }

    private void extendDatabaseExpiryIfDue(HttpSession session, UUID sessionId) {
        Long last = attribute(session, EXPIRY_EXTENDED_AT, Long.class);
        if (last == null || System.currentTimeMillis() - last >= EXTEND_EVERY.toMillis()) {
            extendDatabaseExpiry(session, sessionId);
        }
    }

    /** Keeps {@code user_session.expires_at} just past the HTTP session's own idle expiry. */
    private void extendDatabaseExpiry(HttpSession session, UUID sessionId) {
        Instant newExpiry = Instant.now().plus(idleTimeout).plus(EXTEND_EVERY);
        sessionService.find(sessionId).ifPresent(row -> sessionService.markRefreshed(row, newExpiry));
        session.setAttribute(EXPIRY_EXTENDED_AT, System.currentTimeMillis());
    }

    private static void invalidateQuietly(HttpSession session) {
        try {
            session.invalidate();
        } catch (IllegalStateException alreadyInvalid) {
            // nothing to do
        }
    }

    private static <T> T attribute(HttpSession session, String name, Class<T> type) {
        Object value = session.getAttribute(name);
        return type.isInstance(value) ? type.cast(value) : null;
    }

    /** Outcome of {@link #resolve}. */
    public record Resolution(PlatformUserDetails principal, boolean ended) {
        static final Resolution ANONYMOUS = new Resolution(null, false);
        static final Resolution ENDED = new Resolution(null, true);
    }
}
