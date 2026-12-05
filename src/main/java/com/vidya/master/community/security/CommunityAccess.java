package com.vidya.master.community.security;

import com.vidya.security.access.PlatformAccountRule;

/**
 * Service-level authorization rules for the community detail tables ({@code CommunityDetailService}).
 *
 * <p>Each rule combines up to four checks, following {@code SchoolAccess}:
 * <ol>
 *   <li><b>Permission</b>: one specific {@code COMMUNITY_*} permission, resolved from the database
 *       (roles, overrides, Super Admin grant-all). Never a role name. No rule grants more than one kind of
 *       detail, and read, edit and approve are separate permissions.</li>
 *   <li><b>Platform account</b>: required when the permission is platform-scoped in the catalogue
 *       ({@code COMMUNITY_BANK_DETAILS_EDIT}, {@code COMMUNITY_COMMISSION_EDIT}) or when the data is
 *       platform-only by policy (bank details, read as well as edit).</li>
 *   <li><b>Membership</b> and <b>target community</b>: for community-scoped permissions, the principal must
 *       be a member of the community whose id is the <em>first method argument</em> ({@code #p0}).
 *       {@code TenantAuthorizationService.isCommunityMember} also admits platform administrators.</li>
 * </ol>
 *
 * <p><b>Sensitive data.</b> PAN, Aadhaar and bank account numbers are always masked in responses. No
 * permission in the catalogue authorizes reading them in full or changing PAN/Aadhaar, so no rule here does.
 * Adding one needs a new catalogue permission (a master migration) and is a pending product decision.
 *
 * <p>Changing a rule changes who can see a community's financial and identity data. Keep
 * {@code CommunityAccessRulesTest} in step.
 */
public final class CommunityAccess {

    /** The principal is a platform (not school, portal or community) account. */
    public static final String PLATFORM_ACCOUNT = PlatformAccountRule.PLATFORM_ACCOUNT;

    /** The principal is a member of the community whose id is the first method argument. */
    static final String MEMBER_OF_FIRST_ARG = "@tenantAuthorizationService.isCommunityMember(authentication, #p0)";

    // ------------------------------------------------------------------ personal (PAN/Aadhaar always masked)

    public static final String PERSONAL_READ =
            "hasAuthority('COMMUNITY_PERSONAL_DETAILS_READ') and " + MEMBER_OF_FIRST_ARG;

    /** Profile fields only. PAN and Aadhaar are refused by the service (no sensitive-data permission exists). */
    public static final String PERSONAL_EDIT =
            "hasAuthority('COMMUNITY_PERSONAL_DETAILS_EDIT') and " + MEMBER_OF_FIRST_ARG;

    // ------------------------------------------------------------------ professional and address

    public static final String PROFESSIONAL_READ =
            "hasAuthority('COMMUNITY_PROFESSIONAL_DETAILS_READ') and " + MEMBER_OF_FIRST_ARG;

    public static final String PROFESSIONAL_EDIT =
            "hasAuthority('COMMUNITY_PROFESSIONAL_DETAILS_EDIT') and " + MEMBER_OF_FIRST_ARG;

    public static final String ADDRESS_READ =
            "hasAuthority('COMMUNITY_ADDRESS_DETAILS_READ') and " + MEMBER_OF_FIRST_ARG;

    public static final String ADDRESS_EDIT =
            "hasAuthority('COMMUNITY_ADDRESS_DETAILS_EDIT') and " + MEMBER_OF_FIRST_ARG;

    // ------------------------------------------------------------------ bank (platform-only; account numbers masked)

    /** Platform-only by policy, although the catalogue scopes COMMUNITY_BANK_DETAILS_READ to communities. */
    public static final String BANK_READ = "hasAuthority('COMMUNITY_BANK_DETAILS_READ') and " + PLATFORM_ACCOUNT;

    public static final String BANK_EDIT = "hasAuthority('COMMUNITY_BANK_DETAILS_EDIT') and " + PLATFORM_ACCOUNT;

    // There is deliberately no BANK_APPROVE rule: the backend has no bank-detail approval workflow to protect.

    // ------------------------------------------------------------------ payroll and commission

    public static final String PAYROLL_READ = "hasAuthority('COMMUNITY_PAYROLL_READ') and " + MEMBER_OF_FIRST_ARG;

    public static final String PAYROLL_EDIT = "hasAuthority('COMMUNITY_PAYROLL_EDIT') and " + MEMBER_OF_FIRST_ARG;

    /** Commission terms and the commission ledger. */
    public static final String COMMISSION_READ =
            "hasAuthority('COMMUNITY_COMMISSION_READ') and " + MEMBER_OF_FIRST_ARG;

    /** COMMUNITY_COMMISSION_EDIT is platform-scoped in the catalogue. */
    public static final String COMMISSION_EDIT =
            "hasAuthority('COMMUNITY_COMMISSION_EDIT') and " + PLATFORM_ACCOUNT;

    // ------------------------------------------------------------------ login history (recording is internal)

    public static final String LOGIN_HISTORY_READ =
            "hasAuthority('COMMUNITY_LOGIN_HISTORY_READ') and " + MEMBER_OF_FIRST_ARG;

    private CommunityAccess() {
    }
}
