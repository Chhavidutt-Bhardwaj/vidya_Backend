package com.vidya.web.app.payments;

import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.reporting.PaymentReportViews.CurrencySummary;
import com.vidya.master.payment.reporting.PaymentReportViews.FlowFigures;
import com.vidya.master.payment.reporting.PaymentReportViews.Money;
import com.vidya.master.payment.reporting.PaymentReportViews.ProviderRow;
import com.vidya.master.payment.reporting.PaymentReportViews.RefundRow;
import com.vidya.master.payment.reporting.PaymentReportViews.ReportFilter;
import com.vidya.master.payment.reporting.PaymentReportViews.SchoolRow;
import com.vidya.master.payment.reporting.PaymentReportViews.Summary;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * CSV text of the payment report exports. Follows the tenant dashboard export: cells are quoted when needed and a cell a
 * spreadsheet would run as a formula gets a leading apostrophe; the controller adds the UTF-8 BOM. Money is a plain
 * decimal with its currency in its own column; actual and simulated money are separate rows or columns and are never
 * added together. No internal id, provider reference, callback, idempotency key or offline reference value is written.
 */
final class PaymentReportCsv {

    static final String ACTUAL = "ACTUAL";
    static final String SIMULATED = "SIMULATED";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ENGLISH)
            .withZone(ZoneId.of("Asia/Kolkata"));

    private PaymentReportCsv() {
    }

    /** R1: one row per currency, money type and metric. */
    static String summary(ReportFilter f, Summary s) {
        StringBuilder out = new StringBuilder();
        row(out, "period_from", "period_to", "currency", "money_type", "metric", "count", "amount");
        for (CurrencySummary c : s.currencies()) {
            figures(out, f, c.currency(), ACTUAL, c.actual());
            figures(out, f, c.currency(), SIMULATED, c.simulated());
        }
        return out.toString();
    }

    private static void figures(StringBuilder out, ReportFilter f, String currency, String type, FlowFigures x) {
        metric(out, f, currency, type, "initiated", x.initiated());
        metric(out, f, currency, type, "gross_collected", x.gross());
        metric(out, f, currency, type, "refunded", x.refunded());
        row(out, day(f.from()), day(f.to()), currency, type, "net_collected", "", amount(x.net()));
        metric(out, f, currency, type, "failed", x.failed());
        metric(out, f, currency, type, "cancelled", x.cancelled());
        metric(out, f, currency, type, "open", x.open());
    }

    private static void metric(StringBuilder out, ReportFilter f, String currency, String type, String metric, Money m) {
        row(out, day(f.from()), day(f.to()), currency, type, metric, Long.toString(m.count()), amount(m.amount()));
    }

    /** R2: one row per provider and currency. */
    static String providers(ReportFilter f, List<ProviderRow> rows) {
        StringBuilder out = new StringBuilder();
        row(out, "period_from", "period_to", "provider", "currency", "money_type", "initiated_count", "initiated_amount",
                "gross_collected_count", "gross_collected_amount", "refunded_count", "refunded_amount", "net_collected_amount",
                "failed_count", "failed_amount", "cancelled_count", "cancelled_amount", "open_count", "open_amount");
        for (ProviderRow r : rows) {
            FlowFigures x = r.figures();
            row(out, day(f.from()), day(f.to()), r.provider() == null ? "" : r.provider().name(), r.currency(),
                    r.actual() ? ACTUAL : SIMULATED, n(x.initiated()), a(x.initiated()), n(x.gross()), a(x.gross()),
                    n(x.refunded()), a(x.refunded()), amount(x.net()), n(x.failed()), a(x.failed()), n(x.cancelled()),
                    a(x.cancelled()), n(x.open()), a(x.open()));
        }
        return out.toString();
    }

    static String schoolsHeader() {
        StringBuilder out = new StringBuilder();
        row(out, "period_from", "period_to", "school_code", "school_name", "currency",
                "actual_gross_collected_count", "actual_gross_collected_amount", "actual_refunded_count", "actual_refunded_amount",
                "actual_net_collected_amount", "simulated_gross_collected_count", "simulated_gross_collected_amount",
                "simulated_refunded_count", "simulated_refunded_amount", "simulated_net_collected_amount",
                "initiated_count", "initiated_amount", "failed_count", "failed_amount", "cancelled_count", "cancelled_amount",
                "open_count", "open_amount");
        return out.toString();
    }

    /** R3: one row per school and currency. */
    static void schools(StringBuilder out, ReportFilter f, List<SchoolRow> rows) {
        for (SchoolRow r : rows) {
            row(out, day(f.from()), day(f.to()), nz(r.school().code()), nz(r.school().name()), r.currency(),
                    n(r.actualGross()), a(r.actualGross()), n(r.actualRefunded()), a(r.actualRefunded()), amount(r.actualNet()),
                    n(r.simulatedGross()), a(r.simulatedGross()), n(r.simulatedRefunded()), a(r.simulatedRefunded()),
                    amount(r.simulatedNet()), n(r.initiated()), a(r.initiated()), n(r.failed()), a(r.failed()),
                    n(r.cancelled()), a(r.cancelled()), n(r.open()), a(r.open()));
        }
    }

    static String refundsHeader() {
        StringBuilder out = new StringBuilder();
        row(out, "transaction_code", "school_code", "school_name", "amount", "currency", "provider", "money_type",
                "refunded_at_ist", "refund_time_source", "refund_id", "offline_reference_recorded");
        return out.toString();
    }

    /** R6: one row per refunded payment. */
    static void refunds(StringBuilder out, List<RefundRow> rows) {
        for (RefundRow r : rows) {
            row(out, r.transactionCode(), nz(r.school().code()), nz(r.school().name()), amount(r.amount()), r.currency(),
                    r.provider() == null ? "" : r.provider().name(), r.actual() ? ACTUAL : SIMULATED, time(r.refundedAt()),
                    r.refundTimeFromAudit() ? "AUDIT" : "LAST_UPDATE", nz(r.refundId()),
                    r.provider() != PaymentProvider.MANUAL ? "N/A" : r.offlineReferenceRecorded() ? "YES" : "NO");
        }
    }

    /** A note line written when an export reached its row limit. */
    static void truncated(StringBuilder out, int limit) {
        row(out, "# Export limited to the first " + limit + " rows; narrow the filters to export the rest.");
    }

    // ------------------------------------------------------------------ cells

    static void row(StringBuilder out, String... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(cell(cells[i] == null ? "" : cells[i]));
        }
        out.append('\n');
    }

    /** Quotes a CSV cell; a cell a spreadsheet would run as a formula gets a leading apostrophe. */
    static String cell(String v) {
        String s = !v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0 && !v.matches("-?\\d+(\\.\\d+)?") ? "'" + v : v;
        return s.matches("[^,\"\\r\\n]*") ? s : "\"" + s.replace("\"", "\"\"") + "\"";
    }

    private static String n(Money m) {
        return Long.toString(m.count());
    }

    private static String a(Money m) {
        return amount(m.amount());
    }

    static String amount(BigDecimal value) {
        return value == null ? "" : value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String day(java.time.LocalDate d) {
        return d == null ? "" : d.toString();
    }

    private static String time(Instant i) {
        return i == null ? "" : TIME.format(i);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
