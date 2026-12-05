package com.vidya.master.analytics.repository;

import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.PlanTier;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.security.entity.UserStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Read-only aggregate queries for the Platform Super Admin dashboard (master database only).
 *
 * <p>Every method is one SQL statement whose cost does not grow with the number of rows returned to
 * the page: counts use {@code GROUP BY}, lists use a fixed limit, and the subscriptions of the listed
 * schools are fetched in one {@code IN} query (no N+1). No tenant database is touched.
 */
@Repository
public class PlatformDashboardRepository {

    @PersistenceContext(unitName = "master")
    private EntityManager em;

    // ------------------------------------------------------------------ schools

    public Map<SchoolStatus, Long> countSchoolsByStatus() {
        Map<SchoolStatus, Long> counts = new EnumMap<>(SchoolStatus.class);
        for (Object[] row : em.createQuery(
                "SELECT s.status, COUNT(s) FROM School s GROUP BY s.status", Object[].class).getResultList()) {
            if (row[0] != null) {
                counts.put((SchoolStatus) row[0], (Long) row[1]);
            }
        }
        return counts;
    }

    public record SchoolRow(UUID id, String name, String code, Instant createdAt, SchoolStatus status) {
    }

    public List<SchoolRow> findRecentSchools(int limit) {
        return em.createQuery("""
                        SELECT s.id, s.schoolName, s.schoolCode, s.createdAt, s.status
                        FROM School s ORDER BY s.createdAt DESC, s.schoolCode""", Object[].class)
                .setMaxResults(limit)
                .getResultList().stream()
                .map(r -> new SchoolRow((UUID) r[0], (String) r[1], (String) r[2], (Instant) r[3], (SchoolStatus) r[4]))
                .toList();
    }

    public record SchoolSubscriptionRow(UUID schoolId, SubscriptionStatus status, LocalDate startDate,
                                        LocalDate endDate, String planName) {
    }

    /** All subscriptions of the given schools, in one query. */
    public List<SchoolSubscriptionRow> findSubscriptionsOfSchools(Collection<UUID> schoolIds) {
        if (schoolIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("""
                        SELECT ss.schoolId, ss.status, ss.startDate, ss.endDate, p.name
                        FROM SchoolSubscription ss JOIN ss.plan p
                        WHERE ss.schoolId IN :ids""", Object[].class)
                .setParameter("ids", schoolIds)
                .getResultList().stream()
                .map(r -> new SchoolSubscriptionRow((UUID) r[0], (SubscriptionStatus) r[1], (LocalDate) r[2],
                        (LocalDate) r[3], (String) r[4]))
                .toList();
    }

    // ------------------------------------------------------------------ subscriptions

    public Map<SubscriptionStatus, Long> countSubscriptionsByStatus() {
        Map<SubscriptionStatus, Long> counts = new EnumMap<>(SubscriptionStatus.class);
        for (Object[] row : em.createQuery(
                "SELECT ss.status, COUNT(ss) FROM SchoolSubscription ss GROUP BY ss.status", Object[].class)
                .getResultList()) {
            if (row[0] != null) {
                counts.put((SubscriptionStatus) row[0], (Long) row[1]);
            }
        }
        return counts;
    }

    /** Subscriptions in the given states whose end date falls in [{@code from}, {@code to}]. */
    public long countSubscriptionsEndingBetween(Collection<SubscriptionStatus> statuses, LocalDate from, LocalDate to) {
        return em.createQuery("""
                        SELECT COUNT(ss) FROM SchoolSubscription ss
                        WHERE ss.status IN :statuses AND ss.endDate >= :from AND ss.endDate <= :to""", Long.class)
                .setParameter("statuses", statuses)
                .setParameter("from", from)
                .setParameter("to", to)
                .getSingleResult();
    }

    public record PlanRow(String planCode, String name, PlanTier tier, BillingCycle billingCycle,
                          BigDecimal basePrice, String currency) {
    }

    /** Plans currently offered (status ACTIVE). */
    public List<PlanRow> findActivePlans() {
        return em.createQuery("""
                        SELECT p.planCode, p.name, p.tier, p.billingCycle, p.basePrice, p.currency
                        FROM SubscriptionPlan p WHERE p.status = :active
                        ORDER BY p.basePrice, p.name""", Object[].class)
                .setParameter("active", PlanStatus.ACTIVE)
                .getResultList().stream()
                .map(r -> new PlanRow((String) r[0], (String) r[1], (PlanTier) r[2], (BillingCycle) r[3],
                        (BigDecimal) r[4], (String) r[5]))
                .toList();
    }

    public record PlanCountRow(String planCode, String planName, long count) {
    }

    /** Number of subscriptions in the given states per plan code (all plan versions together). */
    public List<PlanCountRow> countSubscriptionsByPlan(Collection<SubscriptionStatus> statuses) {
        return em.createQuery("""
                        SELECT ss.planCode, MAX(p.name), COUNT(ss)
                        FROM SchoolSubscription ss JOIN ss.plan p
                        WHERE ss.status IN :statuses
                        GROUP BY ss.planCode
                        ORDER BY COUNT(ss) DESC, ss.planCode""", Object[].class)
                .setParameter("statuses", statuses)
                .getResultList().stream()
                .map(r -> new PlanCountRow((String) r[0], (String) r[1], (Long) r[2]))
                .toList();
    }

    // ------------------------------------------------------------------ payments

    public record PaymentAggregateRow(PaymentStatus status, PaymentProvider provider, String currency,
                                      long count, BigDecimal amount) {
    }

    /** Count and amount of payments per status, provider and currency. */
    public List<PaymentAggregateRow> aggregatePayments() {
        return em.createQuery("""
                        SELECT t.status, t.paymentProvider, t.currency, COUNT(t), COALESCE(SUM(t.amount), 0)
                        FROM PaymentTransaction t
                        GROUP BY t.status, t.paymentProvider, t.currency""", Object[].class)
                .getResultList().stream()
                .map(r -> new PaymentAggregateRow((PaymentStatus) r[0], (PaymentProvider) r[1], (String) r[2],
                        (Long) r[3], (BigDecimal) r[4]))
                .toList();
    }

    public record MonthlyPaymentRow(String month, boolean manual, String currency, BigDecimal amount) {
    }

    /**
     * Successful payments per calendar month (in {@code zone}) since {@code since}, split into
     * staff-confirmed manual payments and gateway payments.
     */
    @SuppressWarnings("unchecked")
    public List<MonthlyPaymentRow> sumSuccessfulPaymentsByMonth(Instant since, String zone) {
        List<Object[]> rows = em.createNativeQuery("""
                        SELECT to_char(date_trunc('month', COALESCE(completed_at, created_at) AT TIME ZONE :zone), 'YYYY-MM'),
                               payment_provider = 'MANUAL',
                               currency,
                               COALESCE(SUM(amount), 0)
                        FROM payment_transaction
                        WHERE status = 'SUCCESS' AND COALESCE(completed_at, created_at) >= :since
                        GROUP BY 1, 2, 3""")
                .setParameter("zone", zone)
                .setParameter("since", Timestamp.from(since))
                .getResultList();
        return rows.stream()
                .map(r -> new MonthlyPaymentRow((String) r[0], Boolean.TRUE.equals(r[1]), (String) r[2],
                        r[3] instanceof BigDecimal b ? b : new BigDecimal(r[3].toString())))
                .toList();
    }

    // ------------------------------------------------------------------ onboarding

    public Map<OnboardingStatus, Long> countOnboardingsByStatus() {
        Map<OnboardingStatus, Long> counts = new EnumMap<>(OnboardingStatus.class);
        for (Object[] row : em.createQuery(
                "SELECT o.status, COUNT(o) FROM SchoolOnboarding o GROUP BY o.status", Object[].class).getResultList()) {
            if (row[0] != null) {
                counts.put((OnboardingStatus) row[0], (Long) row[1]);
            }
        }
        return counts;
    }

    public record ActivityRow(String action, String previousStatus, String newStatus, String performedByType,
                              Instant createdAt, String schoolName, String onboardingCode) {
    }

    /** Latest onboarding workflow events, with the school name (one query). */
    public List<ActivityRow> findRecentOnboardingActivity(int limit) {
        return em.createQuery("""
                        SELECT a.action, a.previousStatus, a.newStatus, a.performedByType, a.createdAt,
                               s.schoolName, o.onboardingCode
                        FROM OnboardingActivity a JOIN a.onboarding o LEFT JOIN o.school s
                        ORDER BY a.createdAt DESC""", Object[].class)
                .setMaxResults(limit)
                .getResultList().stream()
                .map(r -> new ActivityRow((String) r[0], (String) r[1], (String) r[2],
                        r[3] == null ? null : r[3].toString(), (Instant) r[4], (String) r[5], (String) r[6]))
                .toList();
    }

    // ------------------------------------------------------------------ users

    public Map<UserStatus, Long> countUsersByStatus() {
        Map<UserStatus, Long> counts = new EnumMap<>(UserStatus.class);
        for (Object[] row : em.createQuery(
                "SELECT u.status, COUNT(u) FROM PlatformUser u GROUP BY u.status", Object[].class).getResultList()) {
            if (row[0] != null) {
                counts.put((UserStatus) row[0], (Long) row[1]);
            }
        }
        return counts;
    }
}
