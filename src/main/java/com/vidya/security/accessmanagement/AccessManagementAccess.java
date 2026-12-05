package com.vidya.security.accessmanagement;

import com.vidya.security.access.PlatformAccountRule;

/**
 * Authorization rules of Platform Access Management (web pages, REST API and service): a database
 * permission plus a platform account. School and community accounts never reach platform-wide role,
 * permission, assignment or override management, whatever permissions they were granted.
 */
public final class AccessManagementAccess {

    public static final String PLATFORM_ACCOUNT = PlatformAccountRule.PLATFORM_ACCOUNT;

    public static final String READ = "hasAuthority('ACCESS_CONTROL_READ') and " + PLATFORM_ACCOUNT;
    public static final String MANAGE = "hasAuthority('ACCESS_CONTROL_READ') and hasAuthority('ACCESS_CONTROL_MANAGE') and "
            + PLATFORM_ACCOUNT;
    /** The REST API's read endpoints: ACCESS_CONTROL_READ, as before, plus the platform account. */
    public static final String API_READ = "hasAuthority('ACCESS_CONTROL_READ') and " + PLATFORM_ACCOUNT;
    /** The REST API's management endpoints: ACCESS_CONTROL_MANAGE alone, as before, plus the platform account. */
    public static final String API_MANAGE = "hasAuthority('ACCESS_CONTROL_MANAGE') and " + PLATFORM_ACCOUNT;

    private AccessManagementAccess() {
    }
}
