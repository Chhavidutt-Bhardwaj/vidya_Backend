package com.vidya.master.payment.reporting;

import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.payment.management.PaymentManagementViews.SchoolRef;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

/**
 * Views of the platform payment reports ({@code /app/payments/reports}) and payment histories.
 *
 * <p>These records are the only report data handed to templates and CSV exports. They have no field for the provider
 * callback, idempotency key, row version, staff notes, offline refund reference (only whether one was recorded), audit IP
 * or correlation id. Payment and school ids are carried only to build links; they are never printed.
 *
 * <p><b>Money.</b> Every amount is in one currency: figures are always grouped by currency and never added across
 * currencies. <b>Actual</b> figures are money really received or returned: MANUAL (offline) payments, and gateway payments
 * only when the gateways are live. <b>Simulated</b> figures are gateway payments while the gateways are simulated; they are
 * test records and are never shown or exported as collected money.
 */
public final class PaymentReportViews {

    /** Day boundaries of every report date filter (the payment directory uses the same zone). */
    public static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    private PaymentReportViews() {
    }

    /**
     * Report filters, already validated by the caller.
     *
     * @param from     first day (inclusive, {@link #ZONE}); null for no lower bound
     * @param to       last day (inclusive, {@link #ZONE}); null for no upper bound
     * @param schoolId only this school's payments
     * @param provider only this provider's payments
     * @param currency only payments in this (upper-case) currency
     */
    public record ReportFilter(LocalDate from, LocalDate to, UUID schoolId, PaymentProvider provider, String currency) {

        public static ReportFilter none() {
            return new ReportFilter(null, null, null, null, null);
        }

        /** Start of the first day, or null. */
        public Instant fromInstant() {
            return from == null ? null : from.atStartOfDay(ZONE).toInstant();
        }

        /** Start of the day after the last day (exclusive bound), or null. */
        public Instant toExclusive() {
            return to == null ? null : to.plusDays(1).atStartOfDay(ZONE).toInstant();
        }
    }

    /** A count of payments and their total amount (one currency). */
    public record Money(long count, BigDecimal amount) {
        public static final Money ZERO = new Money(0, BigDecimal.ZERO);

        public Money plus(Money other) {
            return new Money(count + other.count, amount.add(other.amount));
        }

        public boolean isZero() {
            return count == 0 && amount.signum() == 0;
        }
    }

    /**
     * Flow figures of one group of payments (one currency) over the report period, each on its own event time:
     *
     * @param initiated payments initiated in the period ({@code initiated_at})
     * @param gross     payments that succeeded in the period ({@code completed_at}), including ones refunded since: a refund
     *                  is never taken off gross
     * @param refunded  payments refunded in the period (time of the refund's audit entry; {@code updated_at} only for a
     *                  refund without one)
     * @param failed    payments that failed in the period ({@code completed_at})
     * @param cancelled payments cancelled in the period ({@code completed_at})
     * @param open      payments initiated in the period that are still INITIATED or PENDING now
     */
    public record FlowFigures(Money initiated, Money gross, Money refunded, Money failed, Money cancelled, Money open) {
        public static final FlowFigures ZERO = new FlowFigures(Money.ZERO, Money.ZERO, Money.ZERO, Money.ZERO, Money.ZERO, Money.ZERO);

        /** Net collected = gross − refunded, for the same period (negative when refunds exceed collections). */
        public BigDecimal net() {
            return gross.amount().subtract(refunded.amount());
        }

        public FlowFigures plus(FlowFigures o) {
            return new FlowFigures(initiated.plus(o.initiated), gross.plus(o.gross), refunded.plus(o.refunded),
                    failed.plus(o.failed), cancelled.plus(o.cancelled), open.plus(o.open));
        }

        public boolean isZero() {
            return initiated.isZero() && gross.isZero() && refunded.isZero() && failed.isZero() && cancelled.isZero()
                    && open.isZero();
        }
    }

    /** R1: one currency's flow figures, actual and simulated kept apart. */
    public record CurrencySummary(String currency, FlowFigures actual, FlowFigures simulated) {
    }

    /** R2: one provider and currency. {@code actual} tells whether its money is actual or simulated. */
    public record ProviderRow(PaymentProvider provider, String currency, boolean actual, FlowFigures figures) {
    }

    /** R1 and R2 together (they come from the same aggregate query). */
    public record Summary(boolean gatewaysLive, List<CurrencySummary> currencies, List<ProviderRow> providers) {
        public boolean empty() {
            return currencies.isEmpty();
        }

        /** R6 totals: the refunded figures of each currency that has refunds in the period. */
        public List<RefundTotal> refundTotals() {
            return currencies.stream()
                    .filter(c -> !c.actual().refunded().isZero() || !c.simulated().refunded().isZero())
                    .map(c -> new RefundTotal(c.currency(), c.actual().refunded(), c.simulated().refunded())).toList();
        }
    }

    /** Status snapshot: current status of the payments initiated in the period (not an event flow). */
    public record SnapshotRow(String currency, PaymentStatus status, Money actual, Money simulated) {
    }

    /** R3: one school and currency. Collected money is split into actual and simulated; nothing else is collected money. */
    public record SchoolRow(SchoolRef school, String currency, Money initiated, Money actualGross, Money actualRefunded,
                            Money simulatedGross, Money simulatedRefunded, Money failed, Money cancelled, Money open) {
        public BigDecimal actualNet() {
            return actualGross.amount().subtract(actualRefunded.amount());
        }

        public BigDecimal simulatedNet() {
            return simulatedGross.amount().subtract(simulatedRefunded.amount());
        }
    }

    /**
     * R6: one refunded payment.
     *
     * @param refundTimeFromAudit false when the refund has no audit entry and {@code refundedAt} is the row's last update
     * @param offlineReferenceRecorded whether an offline refund reference was recorded (its value is never shown)
     */
    public record RefundRow(UUID paymentId, String transactionCode, SchoolRef school, BigDecimal amount, String currency,
                            PaymentProvider provider, boolean actual, Instant refundedAt, boolean refundTimeFromAudit,
                            String refundId, boolean offlineReferenceRecorded) {
    }

    /** R6 totals: one currency, actual and simulated refunds kept apart. */
    public record RefundTotal(String currency, Money actual, Money simulated) {
    }

    /** R4 / R5: one payment in a subscription's or application's history. */
    public record HistoryLine(UUID paymentId, String transactionCode, BigDecimal amount, String currency, PaymentStatus status,
                              PaymentProvider provider, boolean actual, Instant initiatedAt, Instant completedAt,
                              Instant refundedAt) {
    }

    /**
     * R4 / R5: the payments of one subscription or onboarding application, newest first.
     *
     * @param kind       "subscription" or "onboarding"
     * @param code       the subscription or application code
     * @param linkId     the subscription id (link to its page) or null for an application (linked by code)
     * @param status     the subscription's or application's current status
     */
    public record PaymentHistory(String kind, String code, UUID linkId, String status, SchoolRef school,
                                 List<HistoryLine> lines) {
    }
}
