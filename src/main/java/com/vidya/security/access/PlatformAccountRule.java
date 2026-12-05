package com.vidya.security.access;

/**
 * SpEL fragment for {@code @PreAuthorize}: the signed-in principal is a platform (not school, portal or
 * community) account.
 *
 * <p>The scope comes from the account type stored in the database: the principal is rebuilt from the
 * database on every request (JWT and web session alike), so a token claim, header or request
 * parameter can never change it. Combine it with the module's database permission, for example
 * {@code "hasAuthority('SCHOOL_READ') and " + PLATFORM_ACCOUNT}: several permissions (SCHOOL_READ,
 * SCHOOL_UPDATE, DASHBOARD_READ, ...) are also held by school roles, so the permission alone does not
 * mean "platform-wide".
 */
public final class PlatformAccountRule {

    public static final String PLATFORM_ACCOUNT =
            "principal instanceof T(com.vidya.security.user.PlatformUserDetails) "
                    + "and principal.scope.name() == 'PLATFORM'";

    private PlatformAccountRule() {
    }
}
