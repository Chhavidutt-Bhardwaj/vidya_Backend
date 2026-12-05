package com.vidya.security.usermanagement;

import com.vidya.security.access.PlatformAccountRule;

/**
 * Who may use Platform User Management: one place for the {@code @PreAuthorize} rules on
 * {@link PlatformUserManagementService} and the {@code /app/users/**} pages.
 *
 * <p>Every rule is a platform account ({@link PlatformAccountRule}: scope resolved from the database) plus
 * database permissions from the access migrations. Effective permissions (role grants plus per-user GRANT
 * and DENY overrides) are resolved from the database on every request. USER_READ is also held by school
 * owners and administrators for their own school's users, so the permission alone never means "all
 * platform users". There is no USER_ACTIVATE or USER_ROLE_MANAGE permission in the catalog; status
 * changes use USER_UPDATE (as the school account service does), role changes use the Access Control
 * permissions, sessions use SESSION_READ / SESSION_MANAGE, and the history tab uses AUDIT_READ.
 *
 * <p>These rules only decide who may call an operation. Which accounts an actor may change (never their
 * own, never one with more authority than they could grant, never the last usable Super Admin) is decided
 * by the service with the target loaded from the database.
 */
public final class UserManagementAccess {

    public static final String PLATFORM_ACCOUNT = PlatformAccountRule.PLATFORM_ACCOUNT;

    public static final String READ = "hasAuthority('USER_READ') and " + PLATFORM_ACCOUNT;
    public static final String CREATE = "hasAuthority('USER_READ') and hasAuthority('USER_CREATE') and " + PLATFORM_ACCOUNT;
    public static final String UPDATE = "hasAuthority('USER_READ') and hasAuthority('USER_UPDATE') and " + PLATFORM_ACCOUNT;
    public static final String ROLES_READ = "hasAuthority('USER_READ') and hasAuthority('ACCESS_CONTROL_READ') and " + PLATFORM_ACCOUNT;
    public static final String ROLES_MANAGE = "hasAuthority('USER_READ') and hasAuthority('ACCESS_CONTROL_MANAGE') and " + PLATFORM_ACCOUNT;
    public static final String SESSIONS_READ = "hasAuthority('USER_READ') and hasAuthority('SESSION_READ') and " + PLATFORM_ACCOUNT;
    public static final String SESSIONS_MANAGE = "hasAuthority('USER_READ') and hasAuthority('SESSION_MANAGE') and " + PLATFORM_ACCOUNT;

    private UserManagementAccess() {
    }
}
