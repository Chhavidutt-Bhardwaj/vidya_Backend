package com.vidya.master.school.security;

import com.vidya.security.access.PlatformAccountRule;

/**
 * Who may read or change schools: one place for the {@code @PreAuthorize} rules enforced on
 * {@code SchoolService} and {@code SchoolDetailService} (and reused by the web School Management pages).
 *
 * <h2>Why on the services</h2>
 * The services are the boundary: any caller (REST controller, web page, a future module or job) goes
 * through these rules, so a missing or wrong controller annotation cannot open school data. Controllers
 * may add stricter rules of their own (the platform web pages do), never weaker ones.
 *
 * <h2>Inputs</h2>
 * <ul>
 *   <li><b>Permissions</b> ({@code hasAuthority}) are resolved from the database on every request:
 *       role permissions plus the user's ALLOW/DENY overrides, exactly as {@code EffectiveAccessService}
 *       computes them. Nothing comes from the token, a header or a request parameter.</li>
 *   <li><b>Platform account</b> ({@link PlatformAccountRule}): account scope from the database. Needed
 *       because SCHOOL_READ/SCHOOL_UPDATE are also held by school roles, who must never act platform-wide.</li>
 *   <li><b>This school</b>: {@code TenantAuthorizationService.canAccessSchool}, loaded from the database.
 *       Platform accounts may access any school; school accounts only their own school, community
 *       accounts only assigned schools, and neither while the school is suspended, deactivated or
 *       archived.</li>
 * </ul>
 *
 * <h2>Convention</h2>
 * Every per-school rule reads the school id from the <b>first method argument</b> ({@code #p0}), so a
 * rule never depends on parameter names. {@code SchoolAccessRulesTest} checks that every method using
 * such a rule takes a {@code UUID} first.
 *
 * <h2>System callers</h2>
 * There is no bypass. No scheduled job or internal component calls these services today; one that
 * must would need to run with an explicit, audited system principal holding the required permissions.
 */
public final class SchoolAccess {

    /** The principal is a platform (not school, portal or community) account. */
    public static final String PLATFORM_ACCOUNT = PlatformAccountRule.PLATFORM_ACCOUNT;

    /** The school whose id is the first method argument may be accessed by the principal. */
    static final String FIRST_ARG_SCHOOL = "@tenantAuthorizationService.canAccessSchool(authentication, #p0)";

    // ------------------------------------------------------------------ platform-wide

    /** Lists, counts and statistics across all schools; tenant details. */
    public static final String READ_ALL = "hasAuthority('SCHOOL_READ') and " + PLATFORM_ACCOUNT;

    /** Registering a school directly (outside onboarding). */
    public static final String CREATE = "hasAuthority('SCHOOL_CREATE') and " + PLATFORM_ACCOUNT;

    /** Platform-only updates (linking a tenant). */
    public static final String UPDATE_ANY = "hasAuthority('SCHOOL_UPDATE') and " + PLATFORM_ACCOUNT;

    /** Suspend / reactivate / deactivate / archive: also changes the tenant, so TENANT_SUSPEND too. */
    public static final String CHANGE_STATUS = UPDATE_ANY + " and hasAuthority('TENANT_SUSPEND')";

    /** Verifying or rejecting a school's documents (ONBOARDING_VERIFY is a platform permission). */
    public static final String VERIFY_DOCUMENTS = "hasAuthority('ONBOARDING_VERIFY') and " + PLATFORM_ACCOUNT;

    // ------------------------------------------------------------------ one school (id = first argument)

    /** Reading one school (and its branches, contacts, addresses, boards, documents). */
    public static final String READ_ONE = "hasAuthority('SCHOOL_READ') and " + FIRST_ARG_SCHOOL;

    /** Core details and branches. */
    public static final String UPDATE_ONE = "hasAuthority('SCHOOL_UPDATE') and " + FIRST_ARG_SCHOOL;

    /** Contacts, addresses, boards, documents and the complete profile (also used during onboarding). */
    public static final String UPDATE_DETAILS =
            "(hasAuthority('SCHOOL_UPDATE') or hasAuthority('ONBOARDING_UPDATE')) and " + FIRST_ARG_SCHOOL;

    // ------------------------------------------------------------------ lookup by code / tenant

    /** Before a lookup by code or tenant id: the permission (the school is not known yet). */
    public static final String LOOKUP = "hasAuthority('SCHOOL_READ')";

    /** After a lookup by code or tenant id: the school found must be one the principal may access. */
    public static final String LOOKUP_RESULT = "@tenantAuthorizationService.canAccessSchool(authentication, returnObject.id())";

    private SchoolAccess() {
    }
}
