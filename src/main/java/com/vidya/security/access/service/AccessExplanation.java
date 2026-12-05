package com.vidya.security.access.service;

import com.vidya.security.access.AccessScope;

import java.time.Instant;
import java.util.List;

/**
 * Why a user has (or lacks) each permission. Produced by {@link EffectiveAccessService#explain} from the
 * same resolution that authorizes requests, so {@link #access()} is exactly the user's effective access and
 * every line's outcome agrees with it.
 */
public record AccessExplanation(EffectiveAccess access, List<RoleSource> roles, List<Line> permissions) {

    public enum RoleVia { ACCOUNT_TYPE, ASSIGNMENT }

    /** A role considered for the user; {@code counted} is false (with a reason) when it does not apply. */
    public record RoleSource(String code, String name, AccessScope scope, RoleVia via, boolean superUser,
                             boolean counted, String ignoredReason, Instant validUntil) {
    }

    /** How a permission ended up. */
    public enum Outcome {
        /** In the effective permissions. */
        ALLOWED,
        /** Removed by a DENY override. */
        DENIED,
        /** A platform permission removed from a school-bound account. */
        REMOVED_SCOPE,
        /** Removed because the school's subscription does not include its feature. */
        REMOVED_FEATURE,
        /** Granted by an override, but the permission is inactive. */
        INACTIVE
    }

    /**
     * One permission: where it came from ({@code fromRoles}: names of the user's roles granting it;
     * {@code fromSuperUser}: a super-user role grants every active permission; {@code granted}: a GRANT
     * override), whether a DENY override applies, and the outcome.
     */
    public record Line(String code, String name, String module, List<String> fromRoles, boolean fromSuperUser,
                       boolean granted, boolean denied, Outcome outcome) {
        public boolean allowed() {
            return outcome == Outcome.ALLOWED;
        }
    }
}
