package com.vidya.master.payment.reporting.repository;

import com.vidya.master.payment.reporting.PaymentReportViews.ReportFilter;
import com.vidya.master.payment.reporting.PaymentReportViews;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Aggregate queries of the payment reports over {@code payment_transaction} and {@code audit_log} (master database). Every
 * total is computed by PostgreSQL ({@code COUNT}/{@code SUM ... FILTER}), grouped by currency; no payment rows are loaded
 * to add them up. Read only.
 *
 * <p><b>Event times</b> (the "flow" basis):
 * <ul>
 *   <li>initiated: {@code initiated_at};</li>
 *   <li>succeeded (gross): {@code completed_at} of SUCCESS and REFUNDED payments (a refund keeps the success time);</li>
 *   <li>failed / cancelled: {@code completed_at};</li>
 *   <li>refunded: {@code created_at} of the payment's REFUNDED status-change audit entry, else {@code updated_at};</li>
 *   <li>open: still INITIATED/PENDING, by {@code initiated_at}.</li>
 * </ul>
 * A row written before {@code completed_at} was kept falls back to {@code created_at} (as on the platform dashboard).
 */
@Repository
public class PaymentReportRepository {

    /** Payments whose money is actual: MANUAL always, every provider when the gateways are live. */
    public static String actual(String alias, boolean gatewaysLive) {
        return gatewaysLive ? "TRUE" : "(" + alias + ".payment_provider = 'MANUAL')";
    }

    /** Success (or failure / cancellation) time of a closed payment. */
    static final String CLOSED_AT = "COALESCE(p.completed_at, p.created_at)";

    @PersistenceContext(unitName = "master")
    private EntityManager em;

    // ====================================================================== shared fragments

    /** Filters on payment alias {@code p}: school, provider, currency. */
    static String filters(ReportSql q, ReportFilter f, String alias) {
        StringBuilder sb = new StringBuilder();
        if (f.schoolId() != null) {
            sb.append(" AND ").append(alias).append(".school_id = ").append(q.param("schoolId", f.schoolId()));
        }
        if (f.provider() != null) {
            sb.append(" AND ").append(alias).append(".payment_provider = ").append(q.param("provider", f.provider().name()));
        }
        if (f.currency() != null) {
            sb.append(" AND UPPER(").append(alias).append(".currency) = ").append(q.param("currency", f.currency()));
        }
        return sb.toString();
    }

    /**
     * CTE {@code refunds}: every REFUNDED payment (matching {@code where}) with its refund time, refund id and whether an
     * offline reference was recorded, read from its first REFUNDED status-change audit entry (one indexed lookup per
     * refunded payment). The offline reference itself is never selected.
     */
    static String refundsCte(String where) {
        return """
                refunds AS (
                    SELECT p.id, p.transaction_code, p.school_id, p.payment_provider, p.currency, p.amount,
                           COALESCE(ra.created_at, p.updated_at) AS refunded_at,
                           (ra.created_at IS NOT NULL) AS from_audit,
                           ra.refund_id,
                           COALESCE(ra.offline, FALSE) AS offline
                    FROM payment_transaction p
                    LEFT JOIN LATERAL (
                        SELECT al.created_at, al.new_value ->> 'refundId' AS refund_id,
                               jsonb_exists(al.new_value, 'offlineReference') AS offline
                        FROM audit_log al
                        WHERE al.entity_type = 'PAYMENT_TRANSACTION' AND al.entity_id = p.id
                          AND al.action = 'STATUS_CHANGE' AND al.new_value ->> 'status' = 'REFUNDED'
                        ORDER BY al.created_at
                        LIMIT 1) ra ON TRUE
                    WHERE p.status = 'REFUNDED'""" + where + ")";
    }

    // ====================================================================== R1 / R2

    /** Flow figures of one provider and currency. */
    public record FlowRow(String provider, String currency, long ic, BigDecimal ia, long gc, BigDecimal ga, long rc,
                          BigDecimal ra, long fc, BigDecimal fa, long cc, BigDecimal ca, long oc, BigDecimal oa) {
    }

    /** R1/R2: flow figures per provider and currency (rows with no activity in the period are left out). */
    public List<FlowRow> flowByProvider(ReportFilter f) {
        ReportSql q = new ReportSql();
        Instant from = f.fromInstant();
        Instant to = f.toExclusive();
        String where = filters(q, f, "p");
        String initiated = q.range("p.initiated_at", from, to);
        String closed = q.range(CLOSED_AT, from, to);
        String sql = "WITH " + refundsCte(where) + """
                , flow AS (
                    SELECT p.payment_provider AS provider, UPPER(p.currency) AS currency,
                           COUNT(*) FILTER (WHERE %1$s) AS ic, COALESCE(SUM(p.amount) FILTER (WHERE %1$s), 0) AS ia,
                           COUNT(*) FILTER (WHERE p.status IN ('SUCCESS', 'REFUNDED') AND %2$s) AS gc,
                           COALESCE(SUM(p.amount) FILTER (WHERE p.status IN ('SUCCESS', 'REFUNDED') AND %2$s), 0) AS ga,
                           COUNT(*) FILTER (WHERE p.status = 'FAILED' AND %2$s) AS fc,
                           COALESCE(SUM(p.amount) FILTER (WHERE p.status = 'FAILED' AND %2$s), 0) AS fa,
                           COUNT(*) FILTER (WHERE p.status = 'CANCELLED' AND %2$s) AS cc,
                           COALESCE(SUM(p.amount) FILTER (WHERE p.status = 'CANCELLED' AND %2$s), 0) AS ca,
                           COUNT(*) FILTER (WHERE p.status IN ('INITIATED', 'PENDING') AND %1$s) AS oc,
                           COALESCE(SUM(p.amount) FILTER (WHERE p.status IN ('INITIATED', 'PENDING') AND %1$s), 0) AS oa
                    FROM payment_transaction p
                    WHERE TRUE %3$s
                    GROUP BY 1, 2),
                ref AS (
                    SELECT r.payment_provider AS provider, UPPER(r.currency) AS currency, COUNT(*) AS rc, SUM(r.amount) AS ra
                    FROM refunds r
                    WHERE %4$s
                    GROUP BY 1, 2)
                SELECT f.provider, f.currency, f.ic, f.ia, f.gc, f.ga, COALESCE(ref.rc, 0), COALESCE(ref.ra, 0),
                       f.fc, f.fa, f.cc, f.ca, f.oc, f.oa
                FROM flow f
                LEFT JOIN ref ON ref.provider = f.provider AND ref.currency = f.currency
                WHERE f.ic + f.gc + f.fc + f.cc + f.oc + COALESCE(ref.rc, 0) > 0
                ORDER BY f.currency, f.provider
                """.formatted(initiated, closed, where, q.range("r.refunded_at", from, to));
        return q.rows(em, sql).stream().map(r -> new FlowRow(ReportSql.str(r[0]), ReportSql.str(r[1]),
                ReportSql.lng(r[2]), ReportSql.dec(r[3]), ReportSql.lng(r[4]), ReportSql.dec(r[5]),
                ReportSql.lng(r[6]), ReportSql.dec(r[7]), ReportSql.lng(r[8]), ReportSql.dec(r[9]),
                ReportSql.lng(r[10]), ReportSql.dec(r[11]), ReportSql.lng(r[12]), ReportSql.dec(r[13]))).toList();
    }

    // ====================================================================== status snapshot

    public record SnapshotAggRow(String status, boolean actual, String currency, long count, BigDecimal amount) {
    }

    /** Current status of the payments initiated in the period, per status, actual/simulated and currency. */
    public List<SnapshotAggRow> snapshot(ReportFilter f, boolean gatewaysLive) {
        ReportSql q = new ReportSql();
        String sql = """
                SELECT p.status, %1$s AS actual, UPPER(p.currency), COUNT(*), COALESCE(SUM(p.amount), 0)
                FROM payment_transaction p
                WHERE %2$s %3$s
                GROUP BY 1, 2, 3
                ORDER BY 3, 1, 2
                """.formatted(actual("p", gatewaysLive), q.range("p.initiated_at", f.fromInstant(), f.toExclusive()),
                filters(q, f, "p"));
        return q.rows(em, sql).stream().map(r -> new SnapshotAggRow(ReportSql.str(r[0]), ReportSql.bool(r[1]),
                ReportSql.str(r[2]), ReportSql.lng(r[3]), ReportSql.dec(r[4]))).toList();
    }

    // ====================================================================== R3

    /** Sort keys of the school breakdown → ORDER BY (fixed fragments only). */
    public static String schoolOrder(String sort, boolean ascending) {
        String dir = ascending ? "ASC" : "DESC";
        return switch (sort == null ? "actual" : sort) {
            case "simulated" -> "x.sga " + dir + ", x.aga " + dir;
            case "initiated" -> "x.ia " + dir;
            case "school" -> "LOWER(s.school_name) " + dir;
            default -> "x.aga " + dir + ", x.sga " + dir;
        } + ", LOWER(s.school_name), x.currency, x.school_id";
    }

    public record SchoolAggRow(UUID schoolId, String schoolCode, String schoolName, String schoolStatus, String currency,
                               long ic, BigDecimal ia, long agc, BigDecimal aga, long arc, BigDecimal ara, long sgc,
                               BigDecimal sga, long src, BigDecimal sra, long fc, BigDecimal fa, long cc, BigDecimal ca,
                               long oc, BigDecimal oa) {
    }

    private String schoolRowsSql(ReportSql q, ReportFilter f, boolean gatewaysLive) {
        Instant from = f.fromInstant();
        Instant to = f.toExclusive();
        String where = filters(q, f, "p");
        String initiated = q.range("p.initiated_at", from, to);
        String gross = "p.status IN ('SUCCESS', 'REFUNDED') AND " + q.range(CLOSED_AT, from, to);
        String closed = q.range(CLOSED_AT, from, to);
        String a = actual("p", gatewaysLive);
        String ar = actual("r", gatewaysLive);
        return "WITH " + refundsCte(where) + """
                , flow AS (
                    SELECT p.school_id, UPPER(p.currency) AS currency,
                           COUNT(*) FILTER (WHERE %1$s) AS ic, COALESCE(SUM(p.amount) FILTER (WHERE %1$s), 0) AS ia,
                           COUNT(*) FILTER (WHERE %3$s AND %2$s) AS agc,
                           COALESCE(SUM(p.amount) FILTER (WHERE %3$s AND %2$s), 0) AS aga,
                           COUNT(*) FILTER (WHERE NOT %3$s AND %2$s) AS sgc,
                           COALESCE(SUM(p.amount) FILTER (WHERE NOT %3$s AND %2$s), 0) AS sga,
                           COUNT(*) FILTER (WHERE p.status = 'FAILED' AND %4$s) AS fc,
                           COALESCE(SUM(p.amount) FILTER (WHERE p.status = 'FAILED' AND %4$s), 0) AS fa,
                           COUNT(*) FILTER (WHERE p.status = 'CANCELLED' AND %4$s) AS cc,
                           COALESCE(SUM(p.amount) FILTER (WHERE p.status = 'CANCELLED' AND %4$s), 0) AS ca,
                           COUNT(*) FILTER (WHERE p.status IN ('INITIATED', 'PENDING') AND %1$s) AS oc,
                           COALESCE(SUM(p.amount) FILTER (WHERE p.status IN ('INITIATED', 'PENDING') AND %1$s), 0) AS oa
                    FROM payment_transaction p
                    WHERE TRUE %5$s
                    GROUP BY 1, 2),
                ref AS (
                    SELECT r.school_id, UPPER(r.currency) AS currency,
                           COUNT(*) FILTER (WHERE %6$s) AS arc, COALESCE(SUM(r.amount) FILTER (WHERE %6$s), 0) AS ara,
                           COUNT(*) FILTER (WHERE NOT %6$s) AS src, COALESCE(SUM(r.amount) FILTER (WHERE NOT %6$s), 0) AS sra
                    FROM refunds r
                    WHERE %7$s
                    GROUP BY 1, 2),
                x AS (
                    SELECT f.*, COALESCE(ref.arc, 0) AS arc, COALESCE(ref.ara, 0) AS ara,
                           COALESCE(ref.src, 0) AS src, COALESCE(ref.sra, 0) AS sra
                    FROM flow f
                    LEFT JOIN ref ON ref.school_id = f.school_id AND ref.currency = f.currency
                    WHERE f.ic + f.agc + f.sgc + f.fc + f.cc + f.oc + COALESCE(ref.arc, 0) + COALESCE(ref.src, 0) > 0)
                """.formatted(initiated, gross, a, closed, where, ar, q.range("r.refunded_at", from, to));
    }

    /** R3: one page of school and currency rows. */
    public List<SchoolAggRow> schoolPage(ReportFilter f, boolean gatewaysLive, String sort, boolean ascending,
                                         long offset, int limit) {
        ReportSql q = new ReportSql();
        String sql = schoolRowsSql(q, f, gatewaysLive) + """
                SELECT x.school_id, s.school_code, s.school_name, s.status, x.currency,
                       x.ic, x.ia, x.agc, x.aga, x.arc, x.ara, x.sgc, x.sga, x.src, x.sra, x.fc, x.fa, x.cc, x.ca, x.oc, x.oa
                FROM x
                LEFT JOIN school s ON s.id = x.school_id
                ORDER BY %s
                LIMIT %s OFFSET %s
                """.formatted(schoolOrder(sort, ascending), q.param("lim", limit), q.param("off", offset));
        return q.rows(em, sql).stream().map(r -> new SchoolAggRow(ReportSql.uuid(r[0]), ReportSql.str(r[1]),
                ReportSql.str(r[2]), ReportSql.str(r[3]), ReportSql.str(r[4]),
                ReportSql.lng(r[5]), ReportSql.dec(r[6]), ReportSql.lng(r[7]), ReportSql.dec(r[8]),
                ReportSql.lng(r[9]), ReportSql.dec(r[10]), ReportSql.lng(r[11]), ReportSql.dec(r[12]),
                ReportSql.lng(r[13]), ReportSql.dec(r[14]), ReportSql.lng(r[15]), ReportSql.dec(r[16]),
                ReportSql.lng(r[17]), ReportSql.dec(r[18]), ReportSql.lng(r[19]), ReportSql.dec(r[20]))).toList();
    }

    /** R3: number of school and currency rows. */
    public long schoolCount(ReportFilter f, boolean gatewaysLive) {
        ReportSql q = new ReportSql();
        return q.count(em, schoolRowsSql(q, f, gatewaysLive) + " SELECT COUNT(*) FROM x");
    }

    // ====================================================================== R6

    public record RefundAggRow(UUID paymentId, String transactionCode, UUID schoolId, String schoolCode, String schoolName,
                               String schoolStatus, BigDecimal amount, String currency, String provider, Instant refundedAt,
                               boolean fromAudit, String refundId, boolean offline) {
    }

    private static String refundListSql(ReportSql q, ReportFilter f) {
        return "WITH " + refundsCte(filters(q, f, "p")) + " SELECT %s FROM refunds r LEFT JOIN school s ON s.id = r.school_id WHERE "
                + q.range("r.refunded_at", f.fromInstant(), f.toExclusive());
    }

    /** R6: one page of refunded payments, newest refund first. */
    public List<RefundAggRow> refundPage(ReportFilter f, long offset, int limit) {
        ReportSql q = new ReportSql();
        String sql = refundListSql(q, f).formatted("""
                r.id, r.transaction_code, r.school_id, s.school_code, s.school_name, s.status, r.amount, UPPER(r.currency),
                r.payment_provider, r.refunded_at, r.from_audit, r.refund_id, r.offline""")
                + " ORDER BY r.refunded_at DESC, r.transaction_code LIMIT " + q.param("lim", limit)
                + " OFFSET " + q.param("off", offset);
        return q.rows(em, sql).stream().map(r -> new RefundAggRow(ReportSql.uuid(r[0]), ReportSql.str(r[1]),
                ReportSql.uuid(r[2]), ReportSql.str(r[3]), ReportSql.str(r[4]), ReportSql.str(r[5]), ReportSql.dec(r[6]),
                ReportSql.str(r[7]), ReportSql.str(r[8]), ReportSql.instant(r[9]), ReportSql.bool(r[10]),
                ReportSql.str(r[11]), ReportSql.bool(r[12]))).toList();
    }

    public long refundCount(ReportFilter f) {
        ReportSql q = new ReportSql();
        return q.count(em, refundListSql(q, f).formatted("COUNT(*)"));
    }

    // ====================================================================== R4 / R5

    public record HistoryRow(UUID paymentId, String transactionCode, BigDecimal amount, String currency, String status,
                             String provider, Instant initiatedAt, Instant completedAt, Instant refundedAt) {
    }

    /** Payments of one subscription ({@code column = subscription_id}) or application ({@code onboarding_id}), newest first. */
    public List<HistoryRow> history(String column, UUID id) {
        if (!"subscription_id".equals(column) && !"onboarding_id".equals(column)) {
            throw new IllegalArgumentException("Unknown history link " + column);
        }
        ReportSql q = new ReportSql();
        String sql = """
                SELECT p.id, p.transaction_code, p.amount, UPPER(p.currency), p.status, p.payment_provider,
                       p.initiated_at, p.completed_at,
                       CASE WHEN p.status = 'REFUNDED' THEN COALESCE((
                           SELECT MIN(al.created_at) FROM audit_log al
                           WHERE al.entity_type = 'PAYMENT_TRANSACTION' AND al.entity_id = p.id
                             AND al.action = 'STATUS_CHANGE' AND al.new_value ->> 'status' = 'REFUNDED'), p.updated_at) END
                FROM payment_transaction p
                WHERE p.%s = %s
                ORDER BY p.initiated_at DESC, p.transaction_code
                """.formatted(column, q.param("linkId", id));
        return q.rows(em, sql).stream().map(r -> new HistoryRow(ReportSql.uuid(r[0]), ReportSql.str(r[1]),
                ReportSql.dec(r[2]), ReportSql.str(r[3]), ReportSql.str(r[4]), ReportSql.str(r[5]),
                ReportSql.instant(r[6]), ReportSql.instant(r[7]), ReportSql.instant(r[8]))).toList();
    }
}
