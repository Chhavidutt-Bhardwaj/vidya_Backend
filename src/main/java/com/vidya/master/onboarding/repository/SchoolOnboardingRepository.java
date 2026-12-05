package com.vidya.master.onboarding.repository;

import com.vidya.master.onboarding.entity.OnboardingSource;
import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.onboarding.entity.SchoolOnboarding;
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
 * Spring Data JPA Repository for {@link SchoolOnboarding} entity.
 */
@Repository
public interface SchoolOnboardingRepository extends JpaRepository<SchoolOnboarding, UUID> {

    Optional<SchoolOnboarding> findByOnboardingCode(String onboardingCode);

    Optional<SchoolOnboarding> findBySchoolId(UUID schoolId);

    Page<SchoolOnboarding> findByStatus(OnboardingStatus status, Pageable pageable);

    long countByStatus(OnboardingStatus status);

    long countByStatusIn(java.util.Collection<OnboardingStatus> statuses);

    List<SchoolOnboarding> findByCommunityId(UUID communityId);

    Page<SchoolOnboarding> findByCommunityId(UUID communityId, Pageable pageable);

    Page<SchoolOnboarding> findBySource(OnboardingSource source, Pageable pageable);

    @Query("SELECT o FROM SchoolOnboarding o WHERE " +
            "(:status IS NULL OR o.status = :status) AND " +
            "(:source IS NULL OR o.source = :source) AND " +
            "(:communityId IS NULL OR o.communityId = :communityId)")
    Page<SchoolOnboarding> findWithFilters(
            @Param("status") OnboardingStatus status,
            @Param("source") OnboardingSource source,
            @Param("communityId") UUID communityId,
            Pageable pageable
    );

    @Query("SELECT CASE WHEN COUNT(o) > 0 THEN true ELSE false END " +
            "FROM SchoolOnboarding o, CommunityMember cm " +
            "WHERE o.communityId = cm.community.id " +
            "AND cm.platformUserId = :platformUserId " +
            "AND o.school.id = :schoolId")
    boolean existsByPlatformUserIdAndSchoolId(@Param("platformUserId") UUID platformUserId, @Param("schoolId") UUID schoolId);

    // ------------------------------------------------------------------ platform management (Step 3.4)

    /** Applications per status, counted in the database (overview cards). */
    @Query("SELECT o.status, COUNT(o) FROM SchoolOnboarding o GROUP BY o.status")
    List<Object[]> countGroupedByStatus();

    /** One application with its school, by its public code (detail page). */
    @Query("SELECT o FROM SchoolOnboarding o LEFT JOIN FETCH o.school WHERE o.onboardingCode = :code")
    Optional<SchoolOnboarding> findWithSchoolByOnboardingCode(@Param("code") String code);

    /**
     * Filters shared by {@link #search}. Every parameter is always bound (callers pass "match all" values
     * rather than nulls), except {@code search}, which follows the CAST convention of the school search.
     * Plan and payment filters look at the <b>latest</b> subscription of the school and the <b>latest</b>
     * payment of the application, the same records the list shows.
     */
    String SEARCH_WHERE = " WHERE o.status IN :statuses"
            + " AND o.startedAt >= :from AND o.startedAt < :to"
            + " AND (CAST(:search AS string) IS NULL"
            + "   OR LOWER(s.schoolName) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))"
            + "   OR LOWER(s.schoolCode) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))"
            + "   OR LOWER(s.email) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))"
            + "   OR LOWER(o.onboardingCode) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')))"
            + " AND (:plan = '' OR EXISTS (SELECT 1 FROM SchoolSubscription ss WHERE ss.schoolId = s.id"
            + "   AND ss.planCode = :plan AND ss.createdAt = (SELECT MAX(ss2.createdAt) FROM SchoolSubscription ss2"
            + "   WHERE ss2.schoolId = s.id)))"
            + " AND (:paymentMode = 'ANY'"
            + "   OR (:paymentMode = 'NONE' AND NOT EXISTS (SELECT 1 FROM PaymentTransaction p WHERE p.onboardingId = o.id))"
            + "   OR (:paymentMode = 'STATUS' AND EXISTS (SELECT 1 FROM PaymentTransaction p WHERE p.onboardingId = o.id"
            + "     AND p.status = :paymentStatus AND p.createdAt = (SELECT MAX(p2.createdAt) FROM PaymentTransaction p2"
            + "     WHERE p2.onboardingId = o.id))))";

    /** Search, filter, sort and page applications in the database (list page). */
    @Query(value = "SELECT o FROM SchoolOnboarding o LEFT JOIN FETCH o.school s" + SEARCH_WHERE,
            countQuery = "SELECT COUNT(o) FROM SchoolOnboarding o LEFT JOIN o.school s" + SEARCH_WHERE)
    Page<SchoolOnboarding> search(@Param("statuses") java.util.Collection<OnboardingStatus> statuses,
                                  @Param("from") java.time.Instant from,
                                  @Param("to") java.time.Instant to,
                                  @Param("search") String search,
                                  @Param("plan") String plan,
                                  @Param("paymentMode") String paymentMode,
                                  @Param("paymentStatus") com.vidya.master.payment.entity.PaymentStatus paymentStatus,
                                  Pageable pageable);
}
