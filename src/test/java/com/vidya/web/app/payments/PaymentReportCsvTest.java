package com.vidya.web.app.payments;

import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.management.PaymentManagementViews.SchoolRef;
import com.vidya.master.payment.reporting.PaymentReportViews.CurrencySummary;
import com.vidya.master.payment.reporting.PaymentReportViews.FlowFigures;
import com.vidya.master.payment.reporting.PaymentReportViews.Money;
import com.vidya.master.payment.reporting.PaymentReportViews.ProviderRow;
import com.vidya.master.payment.reporting.PaymentReportViews.RefundRow;
import com.vidya.master.payment.reporting.PaymentReportViews.ReportFilter;
import com.vidya.master.payment.reporting.PaymentReportViews.Summary;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Step 3.9 Phase 3: CSV exports — escaping, formula guard, currency and actual/simulated columns, no internal ids. */
class PaymentReportCsvTest {

    private static Money m(long n, String a) {
        return new Money(n, new BigDecimal(a));
    }

    @Test
    @DisplayName("Cells are quoted when needed and formulas are neutralised; plain numbers stay numbers")
    void escaping() {
        assertThat(PaymentReportCsv.cell("plain")).isEqualTo("plain");
        assertThat(PaymentReportCsv.cell("a,b")).isEqualTo("\"a,b\"");
        assertThat(PaymentReportCsv.cell("say \"hi\"")).isEqualTo("\"say \"\"hi\"\"\"");
        assertThat(PaymentReportCsv.cell("line\nbreak")).isEqualTo("\"line\nbreak\"");
        assertThat(PaymentReportCsv.cell("=HYPERLINK(\"x\")")).startsWith("\"'=HYPERLINK");
        assertThat(PaymentReportCsv.cell("+1+1")).isEqualTo("'+1+1");
        assertThat(PaymentReportCsv.cell("@SUM(A1)")).isEqualTo("'@SUM(A1)");
        assertThat(PaymentReportCsv.cell("-800.00")).isEqualTo("-800.00");
    }

    @Test
    @DisplayName("Summary export: one row per currency, money type and metric; net derived; never mixed")
    void summary() {
        FlowFigures actual = new FlowFigures(m(1, "100"), m(2, "2000"), m(1, "500"), m(0, "0"), m(0, "0"), m(0, "0"));
        FlowFigures simulated = new FlowFigures(m(0, "0"), m(3, "3000"), m(0, "0"), m(1, "50"), m(0, "0"), m(0, "0"));
        String csv = PaymentReportCsv.summary(new ReportFilter(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31), null, null, null),
                new Summary(false, List.of(new CurrencySummary("INR", actual, simulated)), List.of()));
        List<String> lines = csv.lines().toList();
        assertThat(lines.get(0)).isEqualTo("period_from,period_to,currency,money_type,metric,count,amount");
        assertThat(lines).contains("2026-01-01,2026-01-31,INR,ACTUAL,gross_collected,2,2000.00",
                "2026-01-01,2026-01-31,INR,ACTUAL,refunded,1,500.00",
                "2026-01-01,2026-01-31,INR,ACTUAL,net_collected,,1500.00",
                "2026-01-01,2026-01-31,INR,SIMULATED,gross_collected,3,3000.00",
                "2026-01-01,2026-01-31,INR,SIMULATED,net_collected,,3000.00");
        assertThat(lines).hasSize(1 + 2 * 7);
    }

    @Test
    @DisplayName("Provider export carries provider, currency and money type")
    void providers() {
        FlowFigures f = new FlowFigures(m(1, "10"), m(1, "10"), m(0, "0"), m(0, "0"), m(0, "0"), m(0, "0"));
        String csv = PaymentReportCsv.providers(ReportFilter.none(), List.of(
                new ProviderRow(PaymentProvider.MANUAL, "INR", true, f), new ProviderRow(PaymentProvider.RAZORPAY, "USD", false, f)));
        assertThat(csv).contains(",,MANUAL,INR,ACTUAL,1,10.00,1,10.00,0,0.00,10.00,")
                .contains(",,RAZORPAY,USD,SIMULATED,");
    }

    @Test
    @DisplayName("Refund export: no internal ids, offline reference only as YES/NO (N/A for gateways)")
    void refunds() {
        UUID paymentId = UUID.randomUUID();
        UUID schoolId = UUID.randomUUID();
        StringBuilder out = new StringBuilder(PaymentReportCsv.refundsHeader());
        PaymentReportCsv.refunds(out, List.of(
                new RefundRow(paymentId, "TXN-1", new SchoolRef(schoolId, "SCH1", "School, One", "ACTIVE"), new BigDecimal("1180"),
                        "INR", PaymentProvider.MANUAL, true, Instant.parse("2026-03-10T18:30:00Z"), true, "MAN-REFUND-1", true),
                new RefundRow(UUID.randomUUID(), "TXN-2", new SchoolRef(schoolId, "SCH1", "School, One", "ACTIVE"), new BigDecimal("50"),
                        "INR", PaymentProvider.RAZORPAY, false, Instant.parse("2026-03-10T00:00:00Z"), false, null, false)));
        String csv = out.toString();
        assertThat(csv).contains("TXN-1,SCH1,\"School, One\",1180.00,INR,MANUAL,ACTUAL,2026-03-11 00:00:00,AUDIT,MAN-REFUND-1,YES")
                .contains("TXN-2,SCH1,\"School, One\",50.00,INR,RAZORPAY,SIMULATED,2026-03-10 05:30:00,LAST_UPDATE,,N/A")
                .doesNotContain(paymentId.toString()).doesNotContain(schoolId.toString());
    }
}
