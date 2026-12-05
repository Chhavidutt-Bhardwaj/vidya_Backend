package com.vidya.master.analytics.security;

import com.vidya.security.access.PlatformAccountRule;

/**
 * Who may read platform-wide analytics: one place for the {@code @PreAuthorize} rules used by
 * {@code AnalyticsController}, {@code AnalyticsServiceImpl} and {@code PlatformDashboardService}.
 *
 * <h2>Rule</h2>
 * <ol>
 *   <li><b>Platform account.</b> The signed-in principal is a {@code PlatformUserDetails} whose account
 *       scope is {@code PLATFORM}. The scope comes from the account type stored in the database (the
 *       principal is rebuilt from the database on every request), never from the token, a header or a
 *       request parameter. This check is needed because {@code DASHBOARD_READ}, {@code PAYMENT_READ},
 *       {@code SUBSCRIPTION_READ} and {@code ONBOARDING_READ} are also held by school roles
 *       (e.g. SCHOOL_OWNER, PRINCIPAL), and platform analytics span every school.</li>
 *   <li><b>{@code DASHBOARD_READ}</b>, the existing dashboard permission, resolved from the database
 *       (roles, user overrides; Super Admins hold every permission).</li>
 *   <li><b>The read permission of the data returned</b>, the same convention as the school dashboard
 *       API ({@code DASHBOARD_READ} and {@code <MODULE>_READ}).</li>
 * </ol>
 * Platform analytics have no per-school mode: there is no school id to check, and the data never
 * depends on request input other than the bounded {@code months} window.
 */
public final class PlatformAnalyticsAccess {

    /** The principal is a platform (not school, portal or community) account. */
    public static final String PLATFORM_ACCOUNT = PlatformAccountRule.PLATFORM_ACCOUNT;

    private static final String DASHBOARD = "hasAuthority('DASHBOARD_READ') and " + PLATFORM_ACCOUNT;

    /** Executive KPIs: include revenue, MRR/ARR and subscription counts. */
    public static final String KPIS =
            DASHBOARD + " and hasAuthority('PAYMENT_READ') and hasAuthority('SUBSCRIPTION_READ')";

    /** Monthly revenue, payment counts and new subscriptions. */
    public static final String REVENUE_TRENDS =
            DASHBOARD + " and hasAuthority('PAYMENT_READ') and hasAuthority('SUBSCRIPTION_READ')";

    /** Onboarding pipeline counts and sources. */
    public static final String ONBOARDING_FUNNEL = DASHBOARD + " and hasAuthority('ONBOARDING_READ')";

    /** The web Platform dashboard (sections are further filtered per permission inside the service). */
    public static final String PLATFORM_DASHBOARD = DASHBOARD;

    private PlatformAnalyticsAccess() {
    }
}
