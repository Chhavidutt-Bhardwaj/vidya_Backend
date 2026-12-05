package com.vidya.security.access.service;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.api.ApiResponseCode;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.repository.PlatformUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps at least one usable super user. A super user is usable when the account is ACTIVE, not locked,
 * holds an active super-user role (as account type or through an effective assignment) and is not denied
 * any {@link com.vidya.security.access.CriticalPermissions critical permission}.
 *
 * <p>Every change that could take a usable super user away (disabling, suspending or locking one, removing
 * its super-user role, denying it a critical permission) calls {@link #requireAnotherUsableSuperUser} inside its own transaction. The call
 * takes a transaction-scoped advisory lock first, so concurrent changes are checked one after another:
 * two administrators cannot each disable the other and leave nobody able to administer the platform.
 */
@Component
@RequiredArgsConstructor
public class SuperUserGuard {

    /** Advisory lock key shared by every super-user-removing change ("VIDYA SU"). */
    static final long LOCK_KEY = 0x5649_4459_4153_55L;

    private final PlatformUserRepository userRepository;

    /** True when the account can currently sign in (status and lock); says nothing about its roles. */
    public static boolean canSignIn(PlatformUser user) {
        return user.getStatus() == UserStatus.ACTIVE && !user.isAccountLocked();
    }

    /**
     * Throws unless some usable super user other than {@code userId} exists. Must run inside the
     * transaction that makes the change.
     */
    @Transactional(transactionManager = "masterTransactionManager", propagation = Propagation.MANDATORY)
    public void requireAnotherUsableSuperUser(java.util.UUID userId) {
        userRepository.lockSuperUserChanges(LOCK_KEY);
        if (userRepository.countUsableSuperUsersExcept(userId) == 0) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR,
                    "This is the last usable Super Admin account. Make another account a usable Super Admin first.");
        }
    }
}
