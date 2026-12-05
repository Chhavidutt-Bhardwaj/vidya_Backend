package com.vidya.master.subscription.repository;

import com.vidya.master.subscription.entity.SchoolSubscription;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data JPA Repository for {@link SchoolSubscription} entity.
 */
@Repository
public interface SchoolSubscriptionRepository extends JpaRepository<SchoolSubscription, UUID>,
        org.springframework.data.jpa.repository.JpaSpecificationExecutor<SchoolSubscription> {

    Optional<SchoolSubscription> findBySubscriptionCode(String subscriptionCode);

    @Query("SELECT s FROM SchoolSubscription s WHERE s.schoolId = :schoolId AND s.status IN ('TRIAL', 'ACTIVE') ORDER BY s.createdAt DESC")
    List<SchoolSubscription> findActiveSubscriptionsBySchoolId(@Param("schoolId") UUID schoolId);

    List<SchoolSubscription> findBySchoolIdOrderByCreatedAtDesc(UUID schoolId);

    List<SchoolSubscription> findBySchoolId(UUID schoolId);

    Page<SchoolSubscription> findBySchoolId(UUID schoolId, Pageable pageable);

    Page<SchoolSubscription> findByStatus(SubscriptionStatus status, Pageable pageable);

    long countByStatus(SubscriptionStatus status);

    /** Brief rows for the subscriptions of the given schools, in one query (no entity or plan loading). */
    @Query("SELECT new com.vidya.master.subscription.dto.SubscriptionSummaryRow(s.schoolId, s.subscriptionCode, "
            + "s.planCode, s.status, s.startDate, s.endDate) FROM SchoolSubscription s WHERE s.schoolId IN :schoolIds")
    List<com.vidya.master.subscription.dto.SubscriptionSummaryRow> findSummariesBySchoolIds(
            @Param("schoolIds") java.util.Collection<UUID> schoolIds);

    @Query("SELECT s FROM SchoolSubscription s WHERE s.status IN ('TRIAL', 'ACTIVE')")
    List<SchoolSubscription> findAllActiveSubscriptions();

    List<SchoolSubscription> findBySchoolIdIn(java.util.Collection<UUID> schoolIds);

    @org.springframework.data.jpa.repository.Query("SELECT DISTINCT ss.planCode FROM SchoolSubscription ss ORDER BY ss.planCode")
    List<String> findDistinctPlanCodes();

    // ------------------------------------------------------------------ Plan management (read side)

    /** Subscription counts per plan version and status: rows of [planId, status, count]. */
    @Query("SELECT s.plan.id, s.status, COUNT(s) FROM SchoolSubscription s WHERE s.plan.id IN :planIds GROUP BY s.plan.id, s.status")
    List<Object[]> countByPlanIdsGroupedByStatus(@Param("planIds") java.util.Collection<UUID> planIds);

    /** Whether any subscription (in any status, including ended ones) references this plan version. */
    boolean existsByPlan_Id(UUID planId);

    /** Subscriptions of one plan version (the plan itself is not loaded). */
    Page<SchoolSubscription> findByPlan_Id(UUID planId, Pageable pageable);

    // ------------------------------------------------------------------ Subscription management (Step 3.8)

    /**
     * Serializes subscription changes of one school until the transaction ends (PostgreSQL transaction-level
     * advisory lock; no row is changed). Two concurrent "subscribe" requests would otherwise both pass the
     * one-current-subscription check.
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtext(CAST(:key AS text)))) AS locked", nativeQuery = true)
    Integer lockForSchoolChange(@Param("key") String key);

    /** The school's subscriptions in the given statuses, newest first. */
    List<SchoolSubscription> findBySchoolIdAndStatusInOrderByCreatedAtDesc(UUID schoolId,
            java.util.Collection<SubscriptionStatus> statuses);

    /** Subscription counts per status: rows of [status, count]. */
    @Query("SELECT s.status, COUNT(s) FROM SchoolSubscription s GROUP BY s.status")
    List<Object[]> countGroupedByStatus();

    /** Schools holding more than one subscription in the given (current) statuses: rows of [schoolId, count]. */
    @Query("SELECT s.schoolId, COUNT(s) FROM SchoolSubscription s WHERE s.status IN :statuses "
            + "GROUP BY s.schoolId HAVING COUNT(s) > 1 ORDER BY COUNT(s) DESC, s.schoolId")
    List<Object[]> findSchoolsWithSeveral(@Param("statuses") java.util.Collection<SubscriptionStatus> statuses);

    /** Subscriptions of the given schools in the given statuses (with their plan). */
    @Query("SELECT s FROM SchoolSubscription s JOIN FETCH s.plan WHERE s.schoolId IN :schoolIds AND s.status IN :statuses "
            + "ORDER BY s.schoolId, s.createdAt DESC")
    List<SchoolSubscription> findWithPlanBySchoolIdInAndStatusIn(@Param("schoolIds") java.util.Collection<UUID> schoolIds,
            @Param("statuses") java.util.Collection<SubscriptionStatus> statuses);

    /** One subscription with its plan version. */
    @Query("SELECT s FROM SchoolSubscription s JOIN FETCH s.plan WHERE s.id = :id")
    Optional<SchoolSubscription> findWithPlanById(@Param("id") UUID id);
}
