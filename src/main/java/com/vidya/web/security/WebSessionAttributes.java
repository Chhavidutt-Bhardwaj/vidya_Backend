package com.vidya.web.security;

/**
 * Names of the attributes the web UI keeps in the server-side HTTP session (stored in Redis).
 *
 * <p>Only identifiers are stored, never tokens or permissions. On every request
 * {@link WebSessionAuthenticationFilter} uses them to re-check the database session in
 * {@code user_session} and to reload the user's current permissions.
 */
public final class WebSessionAttributes {

    /** {@code platform_user.id} of the signed-in user ({@link java.util.UUID}). */
    public static final String USER_ID = "vidya.web.userId";

    /** Login email of the signed-in user ({@link String}). */
    public static final String EMAIL = "vidya.web.email";

    /** {@code user_session.id} opened by {@code AuthService.login} ({@link java.util.UUID}). */
    public static final String SESSION_ID = "vidya.web.sessionId";

    private WebSessionAttributes() {
    }
}
