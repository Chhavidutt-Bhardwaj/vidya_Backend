package com.vidya.master.onboarding.management;

import com.vidya.master.onboarding.entity.OnboardingSource;
import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.onboarding.entity.OnboardingStep;
import com.vidya.master.onboarding.entity.PerformerType;
import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.school.dto.SchoolAddressResponse;
import com.vidya.master.school.dto.SchoolBoardAffiliationResponse;
import com.vidya.master.school.dto.SchoolContactResponse;
import com.vidya.master.school.dto.SchoolDocumentResponse;
import com.vidya.master.school.entity.SchoolBoard;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.school.entity.SchoolType;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.master.tenant.entity.TenantStatus;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.UserStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Read models of the platform Onboarding pages. Built from database records only; values that do not
 * exist in the backend are absent (null), never invented. Internal ids are carried for form actions but
 * the pages identify applications by their public onboarding code.
 */
public final class OnboardingViews {

    private OnboardingViews() {
    }

    // ------------------------------------------------------------------ overview

    /**
     * @param byStatus every status with its count (zero included)
     * @param byStage  every stage with its count; adds up to {@code total}
     */
    public record Overview(long total, Map<OnboardingStatus, Long> byStatus, Map<OnboardingStage, Long> byStage,
                           List<ActivityItem> recent) {
    }

    /**
     * One audit entry. {@code details} holds only whitelisted, non-personal values (notes and reasons
     * written by staff, plan, transaction and tenant references); never e-mail addresses or error texts.
     */
    public record ActivityItem(String onboardingCode, String schoolName, String action, String previousStatus,
                               String newStatus, String actorName, PerformerType performerType, Instant at,
                               Map<String, String> details) {
    }

    // ------------------------------------------------------------------ list

    public record ListRow(UUID id, String onboardingCode, String schoolName, String schoolCode, String schoolEmail,
                          String contactName, String contactEmail, OnboardingStatus status, OnboardingStage stage,
                          OnboardingSource source, Instant startedAt, Instant submittedAt, Instant updatedAt,
                          PlanSummary plan, PaymentSummary payment, String nextStep) {
    }

    public record PlanSummary(String planCode, BillingCycle billingCycle, BigDecimal finalAmount, String currency,
                              SubscriptionStatus status) {
    }

    /** {@code simulated}: created through a simulated gateway; not evidence that money was received. */
    public record PaymentSummary(String transactionCode, PaymentStatus status, PaymentProvider provider,
                                 boolean simulated) {
    }

    // ------------------------------------------------------------------ detail

    public record Detail(Application application, SchoolInfo school,
                         List<SchoolContactResponse> contacts, List<SchoolAddressResponse> addresses,
                         List<SchoolBoardAffiliationResponse> boards, List<SchoolDocumentResponse> documents,
                         Map<UUID, String> reviewerNames,
                         boolean subscriptionsVisible, List<SubscriptionView> subscriptions,
                         boolean paymentsVisible, List<PaymentView> payments,
                         Provisioning provisioning, List<AdminView> admins,
                         List<ProgressStep> progress, List<ActivityItem> activity,
                         OnboardingAction.Facts facts, Set<OnboardingAction> applicableActions) {
    }

    public record Application(UUID id, String onboardingCode, OnboardingStatus status, OnboardingStage stage,
                              OnboardingSource source, OnboardingStep currentStep, List<String> completedSteps,
                              String rejectionReason, Instant startedAt, Instant submittedAt, Instant completedAt,
                              Instant updatedAt, String nextStep) {
    }

    public record SchoolInfo(UUID id, String schoolCode, String schoolName, String legalName,
                             String registrationNumber, SchoolBoard board, SchoolType schoolType, String email,
                             String phone, String website, SchoolStatus status) {
    }

    public record SubscriptionView(String subscriptionCode, String planCode, Integer planVersion,
                                   BillingCycle billingCycle, BigDecimal baseAmount, BigDecimal discountAmount,
                                   BigDecimal taxAmount, BigDecimal finalAmount, String currency,
                                   SubscriptionStatus status, LocalDate startDate, LocalDate endDate,
                                   Instant createdAt) {
    }

    /**
     * One payment transaction of the application. {@code manual}: offline payment, settled only when
     * authorized staff confirm it ({@code confirmedByName}). {@code simulated}: a gateway transaction from
     * the simulated Razorpay / Cashfree integrations, which never represents money actually received.
     */
    public record PaymentView(String transactionCode, BigDecimal amount, String currency, PaymentStatus status,
                              PaymentProvider provider, PaymentMethod method, String reference, boolean manual,
                              boolean simulated, String confirmedByName, Instant initiatedAt, Instant completedAt) {
    }

    /**
     * Tenant and provisioning state. The failure reason recorded by the engine is internal (it may name
     * hosts or SQL) and is not carried here; {@code currentStep} tells where a failed attempt stopped.
     */
    public record Provisioning(boolean tenantCreated, String tenantCode, TenantStatus tenantStatus,
                               Instant provisionedAt, String provisioningCode, String status, String currentStep,
                               String lastCompletedStep, Integer attemptCount, Instant startedAt,
                               Instant completedAt, boolean running, boolean databaseReady) {
    }

    public record AdminView(String userCode, String fullName, String email, PlatformRole role, UserStatus status,
                            Instant createdAt) {
    }

    /** One step of the progress tracker: {@code state} is done, current, failed or upcoming. */
    public record ProgressStep(String key, String label, String state) {
    }

    // ------------------------------------------------------------------ inputs

    /**
     * List filters, already validated. {@code statuses} is never empty (all statuses when unfiltered);
     * {@code from}/{@code to} bound the application date ({@code to} exclusive).
     */
    public record SearchCriteria(String search, Set<OnboardingStatus> statuses, Instant from, Instant to,
                                 String planCode, PaymentFilter payment) {
    }

    /** Payment filter: any, no payment yet, or the latest payment in one status. */
    public record PaymentFilter(String mode, PaymentStatus status) {
        public static final PaymentFilter ANY = new PaymentFilter("ANY", PaymentStatus.INITIATED);
        public static final PaymentFilter NONE = new PaymentFilter("NONE", PaymentStatus.INITIATED);

        public static PaymentFilter of(PaymentStatus status) {
            return new PaymentFilter("STATUS", status);
        }
    }

    public record PlanOption(UUID id, String planCode, String name, Integer version, BillingCycle billingCycle,
                             BigDecimal basePrice, String currency, boolean custom) {
    }

    /** What happens next for an application in this status (shown in the list), independent of the viewer. */
    public static String nextStep(OnboardingStatus status) {
        if (status == null) {
            return null;
        }
        return switch (status) {
            case DRAFT -> "Waiting for the school to submit";
            case SUBMITTED -> "Verify application";
            case VERIFICATION_PENDING -> "Waiting for requested information";
            case VERIFIED -> "Select a plan";
            case PLAN_SELECTED -> "Request or waive payment";
            case PAYMENT_PENDING -> "Payment to be received";
            case PAYMENT_COMPLETED, PAYMENT_WAIVED, APPROVAL_PENDING -> "Approve application";
            case APPROVED -> "Start provisioning";
            case PROVISIONING -> "Provisioning in progress";
            case PROVISIONED -> "Create administrator and activate";
            case PROVISIONING_FAILED, FAILED -> "Retry provisioning";
            case ACTIVE, REJECTED, CANCELLED -> "No further action";
        };
    }
}
