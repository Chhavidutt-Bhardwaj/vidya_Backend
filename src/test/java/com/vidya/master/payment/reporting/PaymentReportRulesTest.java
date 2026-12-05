package com.vidya.master.payment.reporting;

import com.vidya.master.payment.reporting.repository.PaymentReportRepository;
import com.vidya.master.payment.reporting.repository.PaymentReconciliationRepository;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.reporting.repository.PaymentReconciliationRepository.Row;
import com.vidya.master.payment.reporting.repository.PaymentReportRepository.FlowRow;
import com.vidya.master.payment.reporting.PaymentReportViews.CurrencySummary;
import com.vidya.master.payment.reporting.PaymentReportViews.ReportFilter;
import com.vidya.master.payment.reporting.PaymentReportViews.Summary;
import com.vidya.master.payment.reporting.ReconciliationViews.ExceptionType;
import com.vidya.master.payment.reporting.ReconciliationViews.Severity;
import com.vidya.master.payment.reporting.ReconciliationViews.Thresholds;
import com.vidya.master.payment.service.PaymentRules;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** Step 3.9 Phase 3: report arithmetic, actual/simulated split, thresholds, severities and exception descriptions. */
class PaymentReportRulesTest {

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    private static FlowRow flow(String provider, String currency, long gc, String ga, long rc, String ra) {
        return new FlowRow(provider, currency, 1, d("1"), gc, d(ga), rc, d(ra), 0, d("0"), 0, d("0"), 0, d("0"));
    }

    private PaymentReportServiceImpl service(boolean live) {
        return new PaymentReportServiceImpl(mock(PaymentReportRepository.class), null, null, null, live);
    }

    @Test
    @DisplayName("Summary: actual (MANUAL) and simulated (gateway) are kept apart, per currency; net = gross − refunds")
    void summarySplit() {
        Summary s = service(false).summarize(List.of(
                flow("MANUAL", "INR", 2, "2000.00", 1, "500.00"),
                flow("RAZORPAY", "INR", 3, "3000.00", 1, "1000.00"),
                flow("CASHFREE", "INR", 1, "700.00", 0, "0"),
                flow("MANUAL", "USD", 1, "10.00", 0, "0")));
        assertThat(s.currencies()).extracting(CurrencySummary::currency).containsExactly("INR", "USD");
        CurrencySummary inr = s.currencies().get(0);
        assertThat(inr.actual().gross().amount()).isEqualByComparingTo("2000.00");
        assertThat(inr.actual().gross().count()).isEqualTo(2);
        assertThat(inr.actual().refunded().amount()).isEqualByComparingTo("500.00");
        assertThat(inr.actual().net()).isEqualByComparingTo("1500.00");
        assertThat(inr.simulated().gross().amount()).as("Razorpay + Cashfree").isEqualByComparingTo("3700.00");
        assertThat(inr.simulated().refunded().amount()).isEqualByComparingTo("1000.00");
        assertThat(inr.simulated().net()).isEqualByComparingTo("2700.00");
        CurrencySummary usd = s.currencies().get(1);
        assertThat(usd.actual().gross().amount()).as("USD never added to INR").isEqualByComparingTo("10.00");
        assertThat(usd.simulated().isZero()).isTrue();
        assertThat(s.providers()).hasSize(4);
        assertThat(s.providers().stream().filter(p -> p.provider() == PaymentProvider.MANUAL).allMatch(p -> p.actual())).isTrue();
        assertThat(s.providers().stream().filter(p -> p.provider() != PaymentProvider.MANUAL).noneMatch(p -> p.actual())).isTrue();
        assertThat(s.refundTotals()).hasSize(1);
        assertThat(s.refundTotals().get(0).actual().amount()).isEqualByComparingTo("500.00");
        assertThat(s.refundTotals().get(0).simulated().amount()).isEqualByComparingTo("1000.00");
    }

    @Test
    @DisplayName("Net can be negative when refunds of earlier collections fall in the period")
    void negativeNet() {
        Summary s = service(false).summarize(List.of(flow("MANUAL", "INR", 0, "0", 1, "800.00")));
        assertThat(s.currencies().get(0).actual().net()).isEqualByComparingTo("-800.00");
    }

    @Test
    @DisplayName("With live gateways every provider is actual money")
    void liveGateways() {
        Summary s = service(true).summarize(List.of(flow("RAZORPAY", "INR", 1, "100.00", 0, "0")));
        assertThat(s.currencies().get(0).actual().gross().amount()).isEqualByComparingTo("100.00");
        assertThat(s.currencies().get(0).simulated().isZero()).isTrue();
    }

    @Test
    @DisplayName("Report days are Asia/Kolkata: the upper bound is exclusive start of the next IST day")
    void istBounds() {
        ReportFilter f = new ReportFilter(LocalDate.of(2026, 3, 10), LocalDate.of(2026, 3, 10), null, null, null);
        assertThat(f.fromInstant()).isEqualTo(Instant.parse("2026-03-09T18:30:00Z"));
        assertThat(f.toExclusive()).isEqualTo(Instant.parse("2026-03-10T18:30:00Z"));
        assertThat(ReportFilter.none().fromInstant()).isNull();
    }

    @Test
    @DisplayName("Thresholds: 24 h defaults (gateway = GATEWAY_CANCEL_AFTER); a choice never goes below them")
    void thresholds() {
        PaymentReconciliationServiceImpl s = new PaymentReconciliationServiceImpl(null, false);
        assertThat(PaymentReconciliationService.GATEWAY_STUCK_AFTER).isEqualTo(PaymentRules.GATEWAY_CANCEL_AFTER);
        Thresholds t = s.thresholds(24);
        assertThat(t.gateway()).isEqualTo(Duration.ofHours(24));
        assertThat(t.manual()).isEqualTo(Duration.ofHours(24));
        assertThat(s.thresholds(1).gatewayHours()).isEqualTo(24);
        assertThat(s.thresholds(72).manualHours()).isEqualTo(72);
        assertThat(PaymentReconciliationService.STUCK_HOURS.get(0)).isEqualTo(24);
    }

    @Test
    @DisplayName("Severities: critical for duplicate success and school mismatch; A11/A12 and old open payments are review")
    void severities() {
        Set<ExceptionType> critical = EnumSet.of(ExceptionType.MULTIPLE_SUCCESS_FOR_SUBSCRIPTION, ExceptionType.SCHOOL_LINK_MISMATCH);
        Set<ExceptionType> review = EnumSet.of(ExceptionType.STUCK_OPEN_PAYMENT, ExceptionType.MISSING_PROVIDER_REFERENCE,
                ExceptionType.REFUNDED_SERVICE_ACTIVE, ExceptionType.REFUND_NOT_VERIFIED);
        for (ExceptionType t : ExceptionType.values()) {
            Severity expected = critical.contains(t) ? Severity.CRITICAL : review.contains(t) ? Severity.REVIEW : Severity.WARNING;
            assertThat(t.severity()).as(t.name()).isEqualTo(expected);
        }
        assertThat(Severity.CRITICAL.rank()).isLessThan(Severity.WARNING.rank());
        assertThat(Severity.WARNING.rank()).isLessThan(Severity.REVIEW.rank());
        assertThat(ReconciliationViews.types()).extracting(ExceptionType::code)
                .contains("A1", "A2", "A3", "A4", "A5", "A6", "A7", "A8", "A9", "A10", "A11", "A12", "B1", "B2");
    }

    private static Row row(ExceptionType type, String provider, String info, long n) {
        return new Row(type, UUID.randomUUID(), "TXN-1", UUID.randomUUID(), "SCH1", "School", "ACTIVE", d("1000.00"), "INR",
                provider, Instant.now(), UUID.randomUUID(), "SUB-1", d("1180.00"), "INR", "ACTIVE", "ONB-1", "PAYMENT_PENDING",
                n, info);
    }

    @Test
    @DisplayName("Descriptions are server-written, never carry provider references, and A11/A12 say review")
    void descriptions() {
        Thresholds t = new Thresholds(Duration.ofHours(24), Duration.ofHours(48));
        Map<ExceptionType, String> d = new java.util.EnumMap<>(ExceptionType.class);
        for (ExceptionType type : ExceptionType.values()) {
            d.put(type, PaymentReconciliationServiceImpl.describe(row(type, "RAZORPAY", null, 2),
                    PaymentProvider.RAZORPAY, t));
            assertThat(d.get(type)).as(type.name()).isNotBlank().doesNotContain("pay_").doesNotContain("order_");
        }
        assertThat(d.get(ExceptionType.LATE_SUCCESS_AFTER_CANCEL)).contains("cancelled").contains("2 events");
        assertThat(d.get(ExceptionType.LATE_SUCCESS_AFTER_FAILURE)).contains("failed");
        assertThat(d.get(ExceptionType.AMOUNT_DIFFERS_FROM_SUBSCRIPTION)).contains("INR 1,000.00").contains("INR 1,180.00");
        assertThat(d.get(ExceptionType.MULTIPLE_SUCCESS_FOR_SUBSCRIPTION)).startsWith("Subscription SUB-1 has 2 successful");
        assertThat(d.get(ExceptionType.SUCCESS_ONBOARDING_NOT_ADVANCED)).contains("payment pending");
        assertThat(d.get(ExceptionType.REFUNDED_SERVICE_ACTIVE)).startsWith("Review:").contains("not a confirmed error");
        assertThat(d.get(ExceptionType.REFUND_NOT_VERIFIED)).startsWith("Review:");

        assertThat(PaymentReconciliationServiceImpl.describe(row(ExceptionType.REFUND_NOT_VERIFIED, "RAZORPAY", "SIMULATED", 0),
                PaymentProvider.RAZORPAY, t)).contains("no money was returned");
        assertThat(PaymentReconciliationServiceImpl.describe(row(ExceptionType.REFUND_NOT_VERIFIED, "MANUAL", "NO_OFFLINE_REFERENCE", 0),
                PaymentProvider.MANUAL, t)).contains("not treated as failed");
        assertThat(PaymentReconciliationServiceImpl.describe(row(ExceptionType.STUCK_OPEN_PAYMENT, "RAZORPAY", "PENDING", 0),
                PaymentProvider.RAZORPAY, t)).startsWith("Needs gateway check").contains("24 hours");
        assertThat(PaymentReconciliationServiceImpl.describe(row(ExceptionType.STUCK_OPEN_PAYMENT, "RAZORPAY", "INITIATED", 0),
                PaymentProvider.RAZORPAY, t)).contains("still initiated after more than 24 hours");
        assertThat(PaymentReconciliationServiceImpl.describe(row(ExceptionType.STUCK_OPEN_PAYMENT, "MANUAL", "PENDING", 0),
                PaymentProvider.MANUAL, t)).contains("Manual payment still pending after more than 48 hours");
        assertThat(PaymentReconciliationServiceImpl.describe(row(ExceptionType.SCHOOL_LINK_MISMATCH, "MANUAL", "BOTH", 0),
                PaymentProvider.MANUAL, t)).contains("subscription and its onboarding application");
        assertThat(PaymentReconciliationServiceImpl.describe(row(ExceptionType.MISSING_PROVIDER_REFERENCE, "RAZORPAY", "PAYMENT", 0),
                PaymentProvider.RAZORPAY, t)).contains("no provider payment id");
        assertThat(PaymentReconciliationServiceImpl.describe(row(ExceptionType.DUPLICATE_PROVIDER_ORDER, "RAZORPAY", null, 1),
                PaymentProvider.RAZORPAY, t)).isEqualTo("Its provider order id is also recorded on 1 other payment.");
    }

    @Test
    @DisplayName("Exception rows mark gateway payments simulated only while the gateways are simulated")
    void simulatedFlag() {
        Thresholds t = new Thresholds(Duration.ofHours(24), Duration.ofHours(24));
        Row r = row(ExceptionType.STUCK_OPEN_PAYMENT, "RAZORPAY", "INITIATED", 0);
        assertThat(new PaymentReconciliationServiceImpl(null, false).row(r, t).simulated()).isTrue();
        assertThat(new PaymentReconciliationServiceImpl(null, true).row(r, t).simulated()).isFalse();
        assertThat(new PaymentReconciliationServiceImpl(null, false)
                .row(row(ExceptionType.STUCK_OPEN_PAYMENT, "MANUAL", "INITIATED", 0), t).simulated()).isFalse();
    }

    @Test
    @DisplayName("SQL fragments: actual-money predicate and fixed sort fragments")
    void sqlFragments() {
        assertThat(PaymentReportRepository.actual("p", false)).isEqualTo("(p.payment_provider = 'MANUAL')");
        assertThat(PaymentReportRepository.actual("p", true)).isEqualTo("TRUE");
        assertThat(PaymentReportRepository.schoolOrder("evil; DROP TABLE x", false)).startsWith("x.aga DESC");
        assertThat(PaymentReconciliationRepository.order(null)).startsWith("CASE x.type");
        assertThat(PaymentReconciliationRepository.order(ReconciliationViews.Sort.NEWEST)).startsWith("x.event_at DESC");
    }
}
