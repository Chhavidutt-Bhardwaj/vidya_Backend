package com.vidya.security.usermanagement;

import com.vidya.security.entity.UserStatus;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Account lifecycle actions and the states they apply to. The statuses are the database values of
 * {@code platform_user.status} (ACTIVE, INACTIVE, SUSPENDED, DELETED); a lock is {@code locked_until} in the
 * future, the same field the login lockout uses. DELETED accounts are read-only here.
 *
 * <ul>
 *   <li>ACTIVATE: INACTIVE or SUSPENDED → ACTIVE (a lock stays until it is lifted separately).</li>
 *   <li>DEACTIVATE: ACTIVE or SUSPENDED → INACTIVE. Ends every session.</li>
 *   <li>SUSPEND: ACTIVE or INACTIVE → SUSPENDED. Ends every session.</li>
 *   <li>LOCK: an ACTIVE, unlocked account is locked until a chosen time. Ends every session.</li>
 *   <li>UNLOCK: a locked account is unlocked and its failed-attempt counter reset.</li>
 * </ul>
 * Whatever the action, sign-in and every later request re-check status and lock from the database.
 */
public enum AccountAction {

    ACTIVATE("Activate", UserStatus.ACTIVE, false,
            f -> f.status() == UserStatus.INACTIVE || f.status() == UserStatus.SUSPENDED),
    DEACTIVATE("Deactivate", UserStatus.INACTIVE, true,
            f -> f.status() == UserStatus.ACTIVE || f.status() == UserStatus.SUSPENDED),
    SUSPEND("Suspend", UserStatus.SUSPENDED, true,
            f -> f.status() == UserStatus.ACTIVE || f.status() == UserStatus.INACTIVE),
    LOCK("Lock", null, true, f -> f.status() == UserStatus.ACTIVE && !f.locked()),
    UNLOCK("Unlock", null, false, f -> f.status() != UserStatus.DELETED && f.locked());

    /** Facts about one account that decide which actions apply. */
    public record Facts(UserStatus status, boolean locked) {
    }

    private final String label;
    private final UserStatus targetStatus;
    private final boolean removesAccess;
    private final Predicate<Facts> applies;

    AccountAction(String label, UserStatus targetStatus, boolean removesAccess, Predicate<Facts> applies) {
        this.label = label;
        this.targetStatus = targetStatus;
        this.removesAccess = removesAccess;
        this.applies = applies;
    }

    public String label() {
        return label;
    }

    /** The status the action sets, or null for lock / unlock (which leave the status as it is). */
    public UserStatus targetStatus() {
        return targetStatus;
    }

    /** True when the action takes away the account's ability to sign in (sessions are ended). */
    public boolean removesAccess() {
        return removesAccess;
    }

    public boolean appliesTo(Facts facts) {
        return facts.status() != null && applies.test(facts);
    }

    public static List<AccountAction> applicable(Facts facts) {
        Set<AccountAction> result = EnumSet.noneOf(AccountAction.class);
        for (AccountAction a : values()) {
            if (a.appliesTo(facts)) {
                result.add(a);
            }
        }
        return List.copyOf(result);
    }
}
