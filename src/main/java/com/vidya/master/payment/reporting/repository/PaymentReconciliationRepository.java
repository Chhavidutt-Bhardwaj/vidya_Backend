package com.vidya.master.payment.reporting.repository;

import com.vidya.master.payment.reporting.ReconciliationViews.ExceptionType;
import com.vidya.master.payment.reporting.ReconciliationViews;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Detection queries of the reconciliation report over {@code payment_transaction}, {@code audit_log},
 * {@code school_subscription}, {@code school_onboarding} and {@code onboarding_activity}. Each category is one SELECT; the
 * selected categories are combined with UNION ALL, filtered, sorted and paged by PostgreSQL, and the school, subscription
 * and application of every row are joined in the same statement (no per-row queries). Read only.
 *
 * <p>Each category yields at most one row per payment (or per application for A5), so an exception is never listed twice.
 * No provider reference or audit value is selected, only counts and the platform's own statuses.
 */
@Repository
public class PaymentReconciliationRepository {

    /** Statuses of an application that has passed its payment step (A5, A11). */
    static final String PAST_PAYMENT = "('PAYMENT_COMPLETED', 'APPROVAL_PENDING', 'APPROVED', 'PROVISIONING', 'PROVISIONED', "
            + "'ACTIVE', 'PROVISIONING_FAILED')";

    @PersistenceContext(unitName = "master")
    private EntityManager em;

    /** Inputs of one detection run. */
    public record Query(List<ExceptionType> types, UUID schoolId, String provider, Instant from, Instant to,
                        Instant gatewayCutoff, Instant manualCutoff, boolean gatewaysLive) {
    }

    /** One detected exception, before it is described. */
    public record Row(ExceptionType type, UUID paymentId, String transactionCode, UUID schoolId, String schoolCode,
                      String schoolName, String schoolStatus, BigDecimal amount, String currency, String provider,
                      Instant eventAt, UUID subscriptionId, String subscriptionCode, BigDecimal subscriptionAmount,
                      String subscriptionCurrency, String subscriptionStatus, String onboardingCode, String onboardingStatus,
                      long n, String info) {
    }

    // ====================================================================== categories

    private static String ignoredEvent(ExceptionType type, String outcome, String previousStatus) {
        return """
                SELECT '%s' AS type, p.id AS payment_id, p.school_id, MIN(al.created_at) AS event_at, p.subscription_id,
                       p.onboarding_id, COUNT(*) AS n, CAST(NULL AS text) AS info
                FROM audit_log al
                JOIN payment_transaction p ON p.id = al.entity_id
                WHERE al.entity_type = 'PAYMENT_TRANSACTION' AND al.action = 'UPDATE'
                  AND al.new_value ->> 'source' = 'IGNORED_GATEWAY_EVENT' AND al.new_value ->> 'event' = 'SUCCESS'
                  AND al.new_value ->> 'outcome' = '%s'%s
                GROUP BY p.id, p.school_id, p.subscription_id, p.onboarding_id
                """.formatted(type.name(), outcome,
                previousStatus == null ? "" : " AND al.old_value ->> 'status' = '" + previousStatus + "'");
    }

    /** SELECT of one category (fixed SQL; the cut-offs are bound parameters). */
    static String category(ExceptionType type, ReportSql q, Query query) {
        String a = PaymentReportRepository.actual("p", query.gatewaysLive());
        return switch (type) {
            case LATE_SUCCESS_AFTER_CANCEL -> ignoredEvent(type, "IGNORED_TRANSITION", "CANCELLED");
            case LATE_SUCCESS_AFTER_FAILURE -> ignoredEvent(type, "IGNORED_TRANSITION", "FAILED");
            case SUCCESS_FOR_PAID_SUBSCRIPTION -> ignoredEvent(type, "SUBSCRIPTION_ALREADY_PAID", null);
            case REFUSED_SUCCESS_AMOUNT_MISMATCH -> ignoredEvent(type, "AMOUNT_MISMATCH", null);
            case STUCK_OPEN_PAYMENT -> """
                    SELECT '%s', p.id, p.school_id, p.initiated_at, p.subscription_id, p.onboarding_id, CAST(0 AS bigint),
                           CAST(p.status AS text)
                    FROM payment_transaction p
                    WHERE p.status IN ('INITIATED', 'PENDING')
                      AND ((p.payment_provider <> 'MANUAL' AND p.initiated_at < %s)
                        OR (p.payment_provider = 'MANUAL' AND p.initiated_at < %s))
                    """.formatted(type.name(), q.param("gatewayCutoff", query.gatewayCutoff()),
                    q.param("manualCutoff", query.manualCutoff()));
            case SUCCESS_ONBOARDING_NOT_ADVANCED -> """
                    SELECT '%s', p.id, p.school_id, COALESCE(p.completed_at, p.created_at), p.subscription_id, p.onboarding_id,
                           CAST(0 AS bigint), CAST(NULL AS text)
                    FROM payment_transaction p
                    JOIN school_onboarding o ON o.id = p.onboarding_id
                    WHERE p.status = 'SUCCESS' AND o.status IN ('PLAN_SELECTED', 'PAYMENT_PENDING')
                    """.formatted(type.name());
            case ONBOARDING_PAID_WITHOUT_PAYMENT -> """
                    SELECT '%s', CAST(NULL AS uuid), o.school_id, o.updated_at, CAST(NULL AS uuid), o.id, CAST(0 AS bigint),
                           CAST(NULL AS text)
                    FROM school_onboarding o
                    WHERE o.status IN %s
                      AND NOT EXISTS (SELECT 1 FROM onboarding_activity a WHERE a.onboarding_id = o.id
                                      AND (a.action = 'PAYMENT_WAIVED' OR a.new_status = 'PAYMENT_WAIVED'))
                      AND NOT EXISTS (SELECT 1 FROM payment_transaction x WHERE x.onboarding_id = o.id
                                      AND x.status IN ('SUCCESS', 'REFUNDED'))
                    """.formatted(type.name(), PAST_PAYMENT);
            case AMOUNT_DIFFERS_FROM_SUBSCRIPTION -> """
                    SELECT '%s', p.id, p.school_id, COALESCE(p.completed_at, p.created_at), p.subscription_id, p.onboarding_id,
                           CAST(0 AS bigint), CAST(NULL AS text)
                    FROM payment_transaction p
                    JOIN school_subscription s ON s.id = p.subscription_id
                    WHERE p.status = 'SUCCESS'
                      AND (p.amount <> s.final_amount OR UPPER(TRIM(p.currency)) <> UPPER(TRIM(COALESCE(s.currency, 'INR'))))
                    """.formatted(type.name());
            case SCHOOL_LINK_MISMATCH -> """
                    SELECT '%s', p.id, p.school_id, p.initiated_at, p.subscription_id, p.onboarding_id, CAST(0 AS bigint),
                           CAST(CASE WHEN s.school_id IS DISTINCT FROM p.school_id AND s.id IS NOT NULL
                                      AND o.school_id IS DISTINCT FROM p.school_id AND o.id IS NOT NULL THEN 'BOTH'
                                     WHEN s.school_id IS DISTINCT FROM p.school_id AND s.id IS NOT NULL THEN 'SUBSCRIPTION'
                                     ELSE 'ONBOARDING' END AS text)
                    FROM payment_transaction p
                    LEFT JOIN school_subscription s ON s.id = p.subscription_id
                    LEFT JOIN school_onboarding o ON o.id = p.onboarding_id
                    WHERE (s.id IS NOT NULL AND s.school_id IS DISTINCT FROM p.school_id)
                       OR (o.id IS NOT NULL AND o.school_id IS DISTINCT FROM p.school_id)
                    """.formatted(type.name());
            case MULTIPLE_SUCCESS_FOR_SUBSCRIPTION -> """
                    SELECT '%s', p.id, p.school_id, COALESCE(p.completed_at, p.created_at), p.subscription_id, p.onboarding_id,
                           c.n, CAST(NULL AS text)
                    FROM payment_transaction p
                    JOIN (SELECT subscription_id, COUNT(*) AS n FROM payment_transaction
                          WHERE status = 'SUCCESS' AND subscription_id IS NOT NULL
                          GROUP BY subscription_id HAVING COUNT(*) > 1) c ON c.subscription_id = p.subscription_id
                    WHERE p.status = 'SUCCESS'
                    """.formatted(type.name());
            case MISSING_PROVIDER_REFERENCE -> """
                    SELECT '%s', p.id, p.school_id, p.initiated_at, p.subscription_id, p.onboarding_id, CAST(0 AS bigint),
                           CAST(CASE WHEN p.status = 'SUCCESS' AND COALESCE(TRIM(p.provider_transaction_id), '') = ''
                                      AND COALESCE(TRIM(p.provider_order_id), '') = '' THEN 'BOTH'
                                     WHEN p.status = 'SUCCESS' AND COALESCE(TRIM(p.provider_transaction_id), '') = '' THEN 'PAYMENT'
                                     ELSE 'ORDER' END AS text)
                    FROM payment_transaction p
                    WHERE p.payment_provider <> 'MANUAL'
                      AND ((p.status = 'SUCCESS' AND COALESCE(TRIM(p.provider_transaction_id), '') = '')
                        OR COALESCE(TRIM(p.provider_order_id), '') = '')
                    """.formatted(type.name());
            case DUPLICATE_PROVIDER_ORDER -> """
                    SELECT '%s', p.id, p.school_id, p.initiated_at, p.subscription_id, p.onboarding_id, d.n - 1,
                           CAST(NULL AS text)
                    FROM payment_transaction p
                    JOIN (SELECT provider_order_id, COUNT(*) AS n FROM payment_transaction
                          WHERE COALESCE(TRIM(provider_order_id), '') <> ''
                          GROUP BY provider_order_id HAVING COUNT(*) > 1) d ON d.provider_order_id = p.provider_order_id
                    """.formatted(type.name());
            case REFUNDED_SERVICE_ACTIVE -> """
                    SELECT '%s', p.id, p.school_id, r.refunded_at, p.subscription_id, p.onboarding_id, CAST(0 AS bigint),
                           CAST(CASE WHEN s.status IN ('TRIAL', 'ACTIVE') AND o.status IN %s THEN 'BOTH'
                                     WHEN s.status IN ('TRIAL', 'ACTIVE') THEN 'SUBSCRIPTION'
                                     ELSE 'ONBOARDING' END AS text)
                    FROM refunds r
                    JOIN payment_transaction p ON p.id = r.id
                    LEFT JOIN school_subscription s ON s.id = p.subscription_id
                    LEFT JOIN school_onboarding o ON o.id = p.onboarding_id
                    WHERE s.status IN ('TRIAL', 'ACTIVE') OR o.status IN %s
                    """.formatted(type.name(), PAST_PAYMENT, PAST_PAYMENT);
            case REFUND_NOT_VERIFIED -> """
                    SELECT '%s', p.id, p.school_id, r.refunded_at, p.subscription_id, p.onboarding_id, CAST(0 AS bigint),
                           CAST(CASE WHEN p.payment_provider <> 'MANUAL' AND NOT %s THEN 'SIMULATED'
                                     WHEN p.payment_provider <> 'MANUAL' THEN 'GATEWAY'
                                     ELSE 'NO_OFFLINE_REFERENCE' END AS text)
                    FROM refunds r
                    JOIN payment_transaction p ON p.id = r.id
                    WHERE p.payment_provider <> 'MANUAL' OR NOT r.offline
                    """.formatted(type.name(), a);
        };
    }

    private static String severityRank() {
        StringBuilder sb = new StringBuilder("CASE x.type");
        for (ExceptionType t : ExceptionType.values()) {
            sb.append(" WHEN '").append(t.name()).append("' THEN ").append(t.severity().rank());
        }
        return sb.append(" END").toString();
    }

    /** {@code WITH refunds, x} plus the FROM/JOIN/WHERE of the outer query. */
    private static String base(ReportSql q, Query query) {
        List<String> parts = new ArrayList<>();
        for (ExceptionType t : query.types()) {
            parts.add(category(t, q, query));
        }
        StringBuilder where = new StringBuilder(" WHERE ").append(q.range("x.event_at", query.from(), query.to()));
        if (query.schoolId() != null) {
            where.append(" AND x.school_id = ").append(q.param("schoolId", query.schoolId()));
        }
        if (query.provider() != null) {
            where.append(" AND p.payment_provider = ").append(q.param("provider", query.provider()));
        }
        return "WITH " + PaymentReportRepository.refundsCte("") + ", x (type, payment_id, school_id, event_at, subscription_id, "
                + "onboarding_id, n, info) AS (" + String.join(" UNION ALL ", parts) + ") "
                + "%s FROM x "
                + "LEFT JOIN payment_transaction p ON p.id = x.payment_id "
                + "LEFT JOIN school sc ON sc.id = x.school_id "
                + "LEFT JOIN school_subscription sub ON sub.id = x.subscription_id "
                + "LEFT JOIN school_onboarding o ON o.id = x.onboarding_id"
                + where;
    }

    /** ORDER BY of a sort (fixed fragments only). */
    public static String order(ReconciliationViews.Sort sort) {
        return switch (sort == null ? ReconciliationViews.Sort.SEVERITY : sort) {
            case OLDEST -> "x.event_at ASC NULLS LAST";
            case NEWEST -> "x.event_at DESC NULLS LAST";
            case SEVERITY -> severityRank() + ", x.event_at ASC NULLS LAST";
        } + ", p.transaction_code NULLS LAST, x.type, o.onboarding_code";
    }

    /** One page of exceptions. */
    public List<Row> page(Query query, ReconciliationViews.Sort sort, long offset, int limit) {
        if (query.types().isEmpty()) {
            return List.of();
        }
        ReportSql q = new ReportSql();
        String select = """
                SELECT x.type, x.payment_id, p.transaction_code, x.school_id, sc.school_code, sc.school_name, sc.status,
                       p.amount, UPPER(p.currency), p.payment_provider, x.event_at, x.subscription_id, sub.subscription_code,
                       sub.final_amount, UPPER(sub.currency), sub.status, o.onboarding_code, o.status, x.n, x.info""";
        String sql = base(q, query).formatted(select) + " ORDER BY " + order(sort)
                + " LIMIT " + q.param("lim", limit) + " OFFSET " + q.param("off", offset);
        return q.rows(em, sql).stream().map(r -> new Row(ExceptionType.valueOf(ReportSql.str(r[0])), ReportSql.uuid(r[1]),
                ReportSql.str(r[2]), ReportSql.uuid(r[3]), ReportSql.str(r[4]), ReportSql.str(r[5]), ReportSql.str(r[6]),
                ReportSql.decOrNull(r[7]), ReportSql.str(r[8]), ReportSql.str(r[9]), ReportSql.instant(r[10]),
                ReportSql.uuid(r[11]), ReportSql.str(r[12]), ReportSql.decOrNull(r[13]), ReportSql.str(r[14]),
                ReportSql.str(r[15]), ReportSql.str(r[16]), ReportSql.str(r[17]), ReportSql.lng(r[18]), ReportSql.str(r[19])))
                .toList();
    }

    /** Number of exceptions per category for the query (all pages). */
    public Map<ExceptionType, Long> counts(Query query) {
        Map<ExceptionType, Long> counts = new EnumMap<>(ExceptionType.class);
        if (query.types().isEmpty()) {
            return counts;
        }
        ReportSql q = new ReportSql();
        String sql = base(q, query).formatted("SELECT x.type, COUNT(*)") + " GROUP BY x.type";
        for (Object[] r : q.rows(em, sql)) {
            counts.put(ExceptionType.valueOf(ReportSql.str(r[0])), ReportSql.lng(r[1]));
        }
        return counts;
    }
}
