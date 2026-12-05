package com.vidya.master.onboarding.security;

import com.vidya.security.access.PlatformAccountRule;

/**
 * Who may read or act on school onboarding applications: one place for the {@code @PreAuthorize} rules
 * on {@code OnboardingService}, {@code SchoolOnboardingWorkflowService}, {@code OnboardingManagementService}
 * and the platform Onboarding pages ({@code /app/onboarding/**}).
 *
 * <h2>Two kinds of rule</h2>
 * <ul>
 *   <li><b>Per application</b> ({@code ONE_*}): the permission plus
 *       {@code TenantAuthorizationService.canAccessOnboarding} for the application in the <b>first method
 *       argument</b> ({@code #p0}). That check is database-backed: platform accounts may access every
 *       application, community accounts the applications of their community, school accounts only their
 *       own school's. These are the rules the REST API always applied at its controllers; they now hold
 *       on the services too, so no caller can skip them.</li>
 *   <li><b>Platform</b> ({@code PLATFORM_*}): the permission plus a platform account
 *       ({@link PlatformAccountRule}, scope from the database). Used by the platform-wide management
 *       pages and queries. ONBOARDING_READ is also held by SCHOOL_OWNER and community roles, so the
 *       permission alone never means "all applications".</li>
 * </ul>
 *
 * <p>Permissions are the database codes from the access migrations; effective permissions (role grants
 * plus per-user ALLOW/DENY overrides) are resolved from the database on every request. Nothing comes from
 * the token, a header or a request parameter, and no actor id is ever taken from a request.
 *
 * <p>The payment-completed event handler is deliberately not annotated: it is invoked by the payment
 * service (gateway webhook, verified callback or authorized manual confirmation) after that caller's own
 * authorization, and it only advances an application that is awaiting payment.
 */
public final class OnboardingAccess {

    public static final String PLATFORM_ACCOUNT = PlatformAccountRule.PLATFORM_ACCOUNT;

    /** The onboarding application whose id is the first method argument may be accessed by the principal. */
    static final String FIRST_ARG = "@tenantAuthorizationService.canAccessOnboarding(authentication, #p0)";

    // ------------------------------------------------------------------ per application (REST parity)

    public static final String ONE_READ = "hasAuthority('ONBOARDING_READ') and " + FIRST_ARG;
    public static final String ONE_UPDATE = "hasAuthority('ONBOARDING_UPDATE') and " + FIRST_ARG;
    public static final String ONE_VERIFY = "hasAuthority('ONBOARDING_VERIFY') and " + FIRST_ARG;
    public static final String ONE_APPROVE = "hasAuthority('ONBOARDING_APPROVE') and " + FIRST_ARG;
    public static final String ONE_WAIVE = "hasAuthority('ONBOARDING_PAYMENT_WAIVE') and " + FIRST_ARG;
    public static final String ONE_PROVISION = "hasAuthority('TENANT_PROVISION') and " + FIRST_ARG;
    public static final String ONE_ADMIN_CREATE = "hasAuthority('ONBOARDING_ADMIN_CREATE') and " + FIRST_ARG;
    /**
     * Plan selection ({@code selectPlan(onboardingId, PlanSelectionRequest)}): {@link #ONE_UPDATE}, and a discount
     * (a {@code discountAmount} above zero) is a discretionary commercial decision that additionally needs
     * {@code SUBSCRIPTION_MANAGE} on a platform account - the permission platform subscription management uses for
     * discounts. Selecting a plan without a discount is unchanged for every caller with {@code ONBOARDING_UPDATE}.
     */
    public static final String ONE_SELECT_PLAN = ONE_UPDATE + " and (#p1 == null or #p1.discountAmount == null"
            + " or #p1.discountAmount.signum() == 0 or (hasAuthority('SUBSCRIPTION_MANAGE') and " + PLATFORM_ACCOUNT + "))";
    public static final String ONE_ACTIVATE =
            "hasAuthority('ONBOARDING_ACTIVATE') and hasAuthority('TENANT_PROVISION') and " + FIRST_ARG;

    /** Starting an application: community callers only for their own community and member record. */
    public static final String CREATE = "hasAuthority('ONBOARDING_CREATE') and "
            + "@tenantAuthorizationService.canInitiateOnboarding(authentication, #p0.communityId(), #p0.communityMemberId())";

    /** Look-up by code: permission first, then the application found must be accessible. */
    public static final String LOOKUP = "hasAuthority('ONBOARDING_READ')";
    public static final String LOOKUP_RESULT =
            "@tenantAuthorizationService.canAccessOnboarding(authentication, returnObject.id())";

    /** Listing: platform accounts see every application; community members only their community's (#p3). */
    public static final String LIST = "hasAuthority('ONBOARDING_READ') and (" + PLATFORM_ACCOUNT
            + " or (#p3 != null and @tenantAuthorizationService.isCommunityMember(authentication, #p3)))";

    // ------------------------------------------------------------------ platform management

    public static final String PLATFORM_READ = "hasAuthority('ONBOARDING_READ') and " + PLATFORM_ACCOUNT;
    public static final String PLATFORM_UPDATE = "hasAuthority('ONBOARDING_UPDATE') and " + PLATFORM_ACCOUNT;
    public static final String PLATFORM_VERIFY = "hasAuthority('ONBOARDING_VERIFY') and " + PLATFORM_ACCOUNT;
    public static final String PLATFORM_APPROVE = "hasAuthority('ONBOARDING_APPROVE') and " + PLATFORM_ACCOUNT;
    public static final String PLATFORM_WAIVE = "hasAuthority('ONBOARDING_PAYMENT_WAIVE') and " + PLATFORM_ACCOUNT;
    /** Recording that an offline (manual) payment was received. */
    public static final String PLATFORM_CONFIRM_PAYMENT =
            "hasAuthority('PAYMENT_MANUAL_CONFIRM') and hasAuthority('ONBOARDING_UPDATE') and " + PLATFORM_ACCOUNT;
    public static final String PLATFORM_PROVISION = "hasAuthority('TENANT_PROVISION') and " + PLATFORM_ACCOUNT;
    public static final String PLATFORM_ADMIN_CREATE = "hasAuthority('ONBOARDING_ADMIN_CREATE') and " + PLATFORM_ACCOUNT;
    public static final String PLATFORM_ACTIVATE =
            "hasAuthority('ONBOARDING_ACTIVATE') and hasAuthority('TENANT_PROVISION') and " + PLATFORM_ACCOUNT;

    private OnboardingAccess() {
    }
}
