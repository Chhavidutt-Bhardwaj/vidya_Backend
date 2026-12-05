package com.vidya.master.subscription.repository;

import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.SubscriptionPlan;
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
 * Spring Data JPA Repository for {@link SubscriptionPlan} entity.
 */
@Repository
public interface SubscriptionPlanRepository extends JpaRepository<SubscriptionPlan, UUID>,
        org.springframework.data.jpa.repository.JpaSpecificationExecutor<SubscriptionPlan> {

    Optional<SubscriptionPlan> findByPlanCodeAndVersion(String planCode, Integer version);

    Optional<SubscriptionPlan> findFirstByPlanCodeAndStatusOrderByVersionDesc(String planCode, PlanStatus status);

    @Query("SELECT MAX(p.version) FROM SubscriptionPlan p WHERE p.planCode = :planCode")
    Integer findMaxVersionByPlanCode(@Param("planCode") String planCode);

    List<SubscriptionPlan> findByStatus(PlanStatus status);

    Page<SubscriptionPlan> findByStatus(PlanStatus status, Pageable pageable);

    List<SubscriptionPlan> findByTier(com.vidya.master.subscription.entity.PlanTier tier);

    List<SubscriptionPlan> findByIsCustomTrueAndTargetSchoolId(UUID targetSchoolId);

    @Query("SELECT p FROM SubscriptionPlan p WHERE " +
            "p.status = 'ACTIVE' AND " +
            "p.isCustom = false AND " +
            "p.effectiveFrom <= CURRENT_DATE AND " +
            "(p.effectiveTo IS NULL OR p.effectiveTo >= CURRENT_DATE)")
    List<SubscriptionPlan> findActivePublicPlans();

    @Query("SELECT p FROM SubscriptionPlan p WHERE " +
            "p.planCode = :planCode AND " +
            "p.status = 'ACTIVE' AND " +
            "p.effectiveFrom <= CURRENT_DATE AND " +
            "(p.effectiveTo IS NULL OR p.effectiveTo >= CURRENT_DATE) " +
            "ORDER BY p.version DESC")
    List<SubscriptionPlan> findActiveByPlanCode(@Param("planCode") String planCode);

    // ------------------------------------------------------------------ Plan management (read side)

    /** Every version of a plan code, newest first. */
    List<SubscriptionPlan> findByPlanCodeOrderByVersionDesc(String planCode);

    /** Versions of a plan code in one status (e.g. the ACTIVE ones a newly published version may supersede). */
    List<SubscriptionPlan> findByPlanCodeAndStatusOrderByVersionDesc(String planCode, PlanStatus status);

    @Query("SELECT p.status, COUNT(p) FROM SubscriptionPlan p GROUP BY p.status")
    List<Object[]> countGroupedByStatus();

    /**
     * Loads the plans with their entitlements and catalogue features in one query, so mapping a page of plans
     * does not load each plan's features separately.
     */
    @Query("SELECT DISTINCT p FROM SubscriptionPlan p LEFT JOIN FETCH p.features pf LEFT JOIN FETCH pf.feature WHERE p.id IN :ids")
    List<SubscriptionPlan> findWithFeaturesByIdIn(@Param("ids") java.util.Collection<UUID> ids);

    /**
     * Loads a plan for a change that must not overlap another one: its optimistic-lock version is incremented on
     * commit even when only its entitlements change, so a concurrent change of the same plan fails instead of
     * silently mixing both.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.OPTIMISTIC_FORCE_INCREMENT)
    @Query("SELECT p FROM SubscriptionPlan p WHERE p.id = :id")
    Optional<SubscriptionPlan> findForChange(@Param("id") UUID id);

    /**
     * Serializes plan-management changes of one plan (code) until the transaction ends (PostgreSQL transaction-level
     * advisory lock; no row is changed). Two concurrent "new version" requests would otherwise both pass the
     * open-draft check and create two drafts.
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtext(CAST(:key AS text)))) AS locked", nativeQuery = true)
    Integer lockForPlanChange(@Param("key") String key);
}
