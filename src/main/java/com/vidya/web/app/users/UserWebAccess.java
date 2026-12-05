package com.vidya.web.app.users;

import com.vidya.security.usermanagement.UserManagementAccess;

/**
 * Rules on the {@code /app/users/**} handlers: the same platform-account and permission rules as
 * {@link com.vidya.security.usermanagement.PlatformUserManagementService} (checked there again).
 */
public final class UserWebAccess {

    public static final String READ = UserManagementAccess.READ;
    public static final String CREATE = UserManagementAccess.CREATE;
    public static final String UPDATE = UserManagementAccess.UPDATE;
    public static final String ROLES_MANAGE = UserManagementAccess.ROLES_MANAGE;
    public static final String SESSIONS_MANAGE = UserManagementAccess.SESSIONS_MANAGE;

    private UserWebAccess() {
    }
}
