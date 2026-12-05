package com.vidya.master.payment.security;

import com.vidya.master.payment.repository.PaymentTransactionRepository;
import com.vidya.security.access.PlatformAccountRule;
import com.vidya.security.service.TenantAuthorizationService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/**
 * Authorization rules of the payment REST API and the platform payment pages, used from {@code @PreAuthorize}.
 */
@Component("paymentAccess")
@RequiredArgsConstructor
public class PaymentAccess {

    /**
     * Initiating a payment directly is a platform operation: onboarding payments are started through the
     * onboarding workflow. The school must still be one the caller may access.
     */
    public static final String INITIATE = "hasAuthority('PAYMENT_CREATE') and " + PlatformAccountRule.PLATFORM_ACCOUNT
            + " and @tenantAuthorizationService.canAccessSchool(authentication, #request.schoolId)";

    /**
     * Confirming that offline money was received is a platform operation: the permission alone is not enough, the
     * caller must also be a platform account (a community or school account holding the permission through an
     * override or an unusual role assignment is refused). The payment service still checks the payment's school,
     * subscription, application and amount before recording it.
     */
    public static final String MANUAL_CONFIRM = "hasAuthority('PAYMENT_MANUAL_CONFIRM') and " + PlatformAccountRule.PLATFORM_ACCOUNT;

    /**
     * The platform payment pages ({@code /app/payments}) list every school's payments, so they are for platform accounts
     * only. {@code PAYMENT_READ} is also held by school roles (owner, admin, principal, accounts, parent) and can be granted
     * by override, so the permission alone is not enough: the account itself must be a platform account. School-level
     * payment reads keep their own rule ({@code PAYMENT_READ} plus access to the school).
     */
    public static final String PLATFORM_READ = "hasAuthority('PAYMENT_READ') and " + PlatformAccountRule.PLATFORM_ACCOUNT;

    /**
     * Cancelling an open payment from the platform payment page. No separate cancel permission exists, so it uses the
     * permission of the people who settle offline payments ({@code PAYMENT_MANUAL_CONFIRM}), on a platform account.
     */
    public static final String CANCEL = "hasAuthority('PAYMENT_MANUAL_CONFIRM') and " + PlatformAccountRule.PLATFORM_ACCOUNT;

    /**
     * Full refund from the platform payment page. {@code PAYMENT_REFUND} is also held by the school ACCOUNTS role and can
     * be granted by override, so the account must also be a platform account. (The REST refund endpoint keeps its own,
     * role-based rule.)
     */
    public static final String PLATFORM_REFUND = "hasAuthority('PAYMENT_REFUND') and " + PlatformAccountRule.PLATFORM_ACCOUNT;

    /** Verifying (completing) a payment requires access to the school the payment belongs to. */
    public static final String VERIFY = "isAuthenticated() and @paymentAccess.canAccessTransaction(authentication, #request.transactionCode)";

    private final PaymentTransactionRepository paymentRepository;
    private final TenantAuthorizationService tenantAuthorizationService;

    /**
     * Whether the caller may act on the payment with this code: it must exist and belong to a school the caller may
     * access. An unknown code is refused like a forbidden one, so codes cannot be probed.
     */
    public boolean canAccessTransaction(Authentication authentication, String transactionCode) {
        if (transactionCode == null || transactionCode.isBlank()) {
            return false;
        }
        return paymentRepository.findSchoolIdByTransactionCode(transactionCode)
                .map(schoolId -> tenantAuthorizationService.canAccessSchool(authentication, schoolId))
                .orElse(false);
    }
}
