package com.vidya.master.payment.reporting;

import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.management.PaymentManagementViews.SchoolRef;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Views of the payment reconciliation report ({@code /app/payments/reconciliation}). Read only.
 *
 * <p>An exception row never carries a provider reference (gateway payment or order id), the provider callback, an audit
 * entry's values, IP or correlation id. Its description is written by the server from fixed text and the platform's own
 * figures (counts, statuses, amounts).
 */
public final class ReconciliationViews {

    private ReconciliationViews() {
    }

    /** How serious an exception is. Lower rank sorts first. */
    public enum Severity {
        /** A confirmed integrity problem: more than one success for a subscription, or links that disagree on the school. */
        CRITICAL(1, "Critical"),
        /** A likely money or workflow inconsistency that needs reconciling. */
        WARNING(2, "Warning"),
        /** Something to look at; not a confirmed financial error. */
        REVIEW(3, "Review");

        private final int rank;
        private final String label;

        Severity(int rank, String label) {
            this.rank = rank;
            this.label = label;
        }

        public int rank() {
            return rank;
        }

        public String label() {
            return label;
        }
    }

    /**
     * Exception categories. A1–A12 are the categories of the Phase 3 inspection; B1 and B2 come from the ignored gateway
     * events the payment service now records for them. A11 and A12 are review indicators, not confirmed errors.
     */
    public enum ExceptionType {
        LATE_SUCCESS_AFTER_CANCEL("A1", Severity.WARNING, "Late success after cancellation"),
        LATE_SUCCESS_AFTER_FAILURE("B1", Severity.WARNING, "Late success after failure"),
        SUCCESS_FOR_PAID_SUBSCRIPTION("A2", Severity.WARNING, "Success for an already-paid subscription"),
        REFUSED_SUCCESS_AMOUNT_MISMATCH("B2", Severity.WARNING, "Gateway success refused: amount or currency mismatch"),
        STUCK_OPEN_PAYMENT("A3", Severity.REVIEW, "Old open payment"),
        SUCCESS_ONBOARDING_NOT_ADVANCED("A4", Severity.WARNING, "Paid, but application still awaiting payment"),
        ONBOARDING_PAID_WITHOUT_PAYMENT("A5", Severity.WARNING, "Application past payment with no successful payment"),
        AMOUNT_DIFFERS_FROM_SUBSCRIPTION("A6", Severity.WARNING, "Paid amount or currency differs from subscription"),
        SCHOOL_LINK_MISMATCH("A7", Severity.CRITICAL, "School differs from linked subscription or application"),
        MULTIPLE_SUCCESS_FOR_SUBSCRIPTION("A8", Severity.CRITICAL, "Several successful payments for one subscription"),
        MISSING_PROVIDER_REFERENCE("A9", Severity.REVIEW, "Gateway payment missing a provider reference"),
        DUPLICATE_PROVIDER_ORDER("A10", Severity.WARNING, "Provider order id shared by several payments"),
        REFUNDED_SERVICE_ACTIVE("A11", Severity.REVIEW, "Refunded, but subscription or application still active"),
        REFUND_NOT_VERIFIED("A12", Severity.REVIEW, "Refund not independently verified");

        private final String code;
        private final Severity severity;
        private final String title;

        ExceptionType(String code, Severity severity, String title) {
            this.code = code;
            this.severity = severity;
            this.title = title;
        }

        public String code() {
            return code;
        }

        public Severity severity() {
            return severity;
        }

        public String title() {
            return title;
        }
    }

    /** How old an open payment must be to be reported (A3), per kind of payment. */
    public record Thresholds(Duration gateway, Duration manual) {
        public long gatewayHours() {
            return gateway.toHours();
        }

        public long manualHours() {
            return manual.toHours();
        }
    }

    /**
     * Filters, already validated by the caller.
     *
     * @param type       only this category; null for all
     * @param from       first day of the exception's event time (inclusive, Asia/Kolkata)
     * @param to         last day (inclusive)
     * @param stuckHours age (hours) from which an open payment is reported; never below the default thresholds
     */
    public record Criteria(ExceptionType type, UUID schoolId, PaymentProvider provider, LocalDate from, LocalDate to,
                           int stuckHours) {
    }

    /** Sort orders of the exception list. */
    public enum Sort {
        /** Most severe first, then oldest event first (the default). */
        SEVERITY,
        /** Oldest event first. */
        OLDEST,
        /** Newest event first. */
        NEWEST
    }

    /**
     * One exception.
     *
     * @param paymentId       null for an application with no payment (A5)
     * @param eventAt         the time the exception is dated by (see the category)
     * @param subscriptionId  linked subscription (for its page link), or null
     * @param onboardingCode  linked application code (for its page link), or null
     * @param description     server-written explanation
     */
    public record ExceptionRow(ExceptionType type, UUID paymentId, String transactionCode, SchoolRef school, BigDecimal amount,
                               String currency, PaymentProvider provider, boolean simulated, Instant eventAt,
                               UUID subscriptionId, String subscriptionCode, String onboardingCode, String description) {
        public Severity severity() {
            return type.severity();
        }
    }

    /** Count of exceptions per category for the current filters (all pages). */
    public record Counts(Map<ExceptionType, Long> byType) {
        public long total() {
            return byType.values().stream().mapToLong(Long::longValue).sum();
        }

        public long bySeverity(Severity severity) {
            return byType.entrySet().stream().filter(e -> e.getKey().severity() == severity)
                    .mapToLong(Map.Entry::getValue).sum();
        }

        public long of(ExceptionType type) {
            return byType.getOrDefault(type, 0L);
        }
    }

    /** All categories in report order. */
    public static List<ExceptionType> types() {
        return List.of(ExceptionType.values());
    }
}
