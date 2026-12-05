package com.vidya.security.access;

import java.util.Set;

/**
 * Permissions the platform cannot be administered without. They are protected everywhere access is changed
 * on the platform: a critical permission cannot be deactivated or re-scoped, it can be removed from a system
 * role only by a super user, and a super user holding a DENY override of one of them no longer counts as a
 * usable Super Admin (so the last usable one can never be denied them).
 *
 * <p>The codes are also listed in {@code PlatformUserRepository#countUsableSuperUsersExcept}; keep both in step.
 */
public final class CriticalPermissions {

    public static final Set<String> CODES = Set.of(
            "ACCESS_CONTROL_READ", "ACCESS_CONTROL_MANAGE", "USER_READ", "USER_UPDATE");

    private CriticalPermissions() {
    }

    public static boolean isCritical(String code) {
        return code != null && CODES.contains(code);
    }
}
