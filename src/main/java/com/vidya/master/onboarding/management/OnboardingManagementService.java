package com.vidya.master.onboarding.management;

import com.vidya.master.onboarding.security.OnboardingAccess;
import com.vidya.master.payment.dto.PaymentTransactionResponse;
import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.master.workflow.dto.WorkflowActivationResponse;
import com.vidya.master.workflow.dto.WorkflowPaymentInitiateResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Platform-wide onboarding management: the read models of the Onboarding pages and the few actions that
 * need a server-side look-up before delegating to the existing workflow and payment services.
 *
 * <p>Every method is platform-only ({@link OnboardingAccess}): ONBOARDING_READ is also held by school
 * owners and community roles, who must never see other schools' applications. Payment and subscription
 * details are included only when the caller also holds PAYMENT_READ / SUBSCRIPTION_READ.
 */
public interface OnboardingManagementService {

    /** Counts per status and stage (aggregate queries) and the most recent activity. */
    @PreAuthorize(OnboardingAccess.PLATFORM_READ)
    OnboardingViews.Overview overview(int recentLimit);

    /** Search, filter, sort and page in the database; plan, payment and contact loaded per page in batches. */
    @PreAuthorize(OnboardingAccess.PLATFORM_READ)
    Page<OnboardingViews.ListRow> search(OnboardingViews.SearchCriteria criteria, Pageable pageable);

    /** Everything the detail page shows for one application, by its public code. */
    @PreAuthorize(OnboardingAccess.PLATFORM_READ)
    Optional<OnboardingViews.Detail> findByCode(String onboardingCode);

    /** Plan codes that applications currently reference (plan filter options). */
    @PreAuthorize(OnboardingAccess.PLATFORM_READ)
    List<String> planCodesInUse();

    /** Active plans the application's school may be put on: public plans and its own custom plans. */
    @PreAuthorize(OnboardingAccess.PLATFORM_UPDATE)
    List<OnboardingViews.PlanOption> selectablePlans(UUID onboardingId);

    /**
     * Opens an offline (manual) payment for the selected plan's amount. One request per subscription
     * snapshot: repeating it returns the same transaction.
     */
    @PreAuthorize(OnboardingAccess.PLATFORM_UPDATE)
    WorkflowPaymentInitiateResponse requestManualPayment(UUID onboardingId, PaymentMethod method, String notes);

    /**
     * Records that the application's open manual payment was received. The transaction is found on the
     * server (never taken from the request); the confirmer is the authenticated user. Payment and
     * application status change in one transaction.
     */
    @PreAuthorize(OnboardingAccess.PLATFORM_CONFIRM_PAYMENT)
    PaymentTransactionResponse confirmManualPayment(UUID onboardingId, PaymentMethod method, String reference,
                                                    String notes);

    /** Activates a provisioned application once its school administrator exists. */
    @PreAuthorize(OnboardingAccess.PLATFORM_ACTIVATE)
    WorkflowActivationResponse activate(UUID onboardingId, String notes);
}
