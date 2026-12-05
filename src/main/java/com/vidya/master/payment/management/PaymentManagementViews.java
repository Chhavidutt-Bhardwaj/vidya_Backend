package com.vidya.master.payment.management;

import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Views of the platform payment pages ({@code /app/payments}).
 *
 * <p>These records are the only payment data handed to the templates. They deliberately have no field for the provider
 * callback ({@code raw_callback}: gateway payloads, signatures, staff notes), the idempotency key, the row version, or
 * an audit entry's client IP and correlation id. The manual confirmer is reduced to a display name on the server.
 */
public final class PaymentManagementViews {

    /** Most recent audit entries shown on a payment page (the same cap as the subscription page). */
    public static final int HISTORY = 30;

    private PaymentManagementViews() {
    }

    /**
     * Directory search and filters, already validated by the caller.
     *
     * @param q        part of a transaction code, school name or school code; or an exact provider transaction / order id
     * @param schoolId only this school's payments
     * @param from     first initiated day (inclusive), Asia/Kolkata
     * @param to       last initiated day (inclusive), Asia/Kolkata
     */
    public record Criteria(String q, PaymentStatus status, PaymentProvider provider, UUID schoolId, LocalDate from,
                           LocalDate to) {
    }

    /** A school a payment belongs to; {@code name} is "Unknown school" when the row could not be found. */
    public record SchoolRef(UUID id, String code, String name, String status) {
    }

    /** The subscription a payment pays for. */
    public record SubscriptionRef(UUID id, String code, String planCode, Integer planVersion, String status,
                                  BigDecimal finalAmount, String currency) {
    }

    /** The onboarding application a payment belongs to. */
    public record OnboardingRef(UUID id, String code, String status) {
    }

    /** One directory row. */
    public record Row(UUID id, String transactionCode, SchoolRef school, BigDecimal amount, String currency,
                      PaymentProvider provider, PaymentMethod method, boolean simulated, PaymentStatus status,
                      Instant initiatedAt, Instant completedAt, SubscriptionRef subscription, OnboardingRef onboarding) {
    }

    /**
     * One audit entry: what happened, the status change, where the change came from (gateway verification, webhook,
     * manual confirmation, system or platform cancellation, refund, ignored gateway event), the recorded reason, the
     * refund id of a refund, who did it ("System" without a user) and when. Nothing else from the audit row is carried
     * (in particular not a manual refund's offline reference).
     */
    public record HistoryEntry(String action, PaymentStatus fromStatus, PaymentStatus toStatus, String source,
                               String reason, String refundId, String actorName, Instant at) {
    }

    /**
     * Which operations the payment allows now (the payment service's rules); null means allowed, otherwise why not.
     * Whether the signed-in user may perform them is decided separately, and both are checked again on submit.
     */
    public record Eligibility(String confirmRefusal, String cancelRefusal, String refundRefusal) {
        public boolean canConfirm() {
            return confirmRefusal == null;
        }

        public boolean canCancel() {
            return cancelRefusal == null;
        }

        public boolean canRefund() {
            return refundRefusal == null;
        }
    }

    /** The payment page. */
    public record Detail(UUID id, String transactionCode, PaymentStatus status, BigDecimal amount, String currency,
                         PaymentProvider provider, PaymentMethod method, boolean simulated, String providerOrderId,
                         String providerTransactionId, String failureReason, Instant initiatedAt, Instant completedAt,
                         Instant createdAt, Instant updatedAt, SchoolRef school, SubscriptionRef subscription,
                         OnboardingRef onboarding, String confirmedByName, List<HistoryEntry> history,
                         Eligibility eligibility) {

        public boolean manual() {
            return provider == PaymentProvider.MANUAL;
        }
    }

    /** Razorpay, Cashfree and the other gateway integrations are simulated; only MANUAL payments are real money. */
    public static boolean simulated(PaymentProvider provider) {
        return provider != null && provider != PaymentProvider.MANUAL;
    }
}
