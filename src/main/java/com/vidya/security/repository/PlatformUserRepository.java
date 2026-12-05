package com.vidya.security.repository;

import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.entity.UserStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PlatformUserRepository extends JpaRepository<PlatformUser, UUID> {

    Optional<PlatformUser> findByEmailIgnoreCase(String email);

    Optional<PlatformUser> findByUserCode(String userCode);

    boolean existsByEmailIgnoreCase(String email);

    java.util.List<PlatformUser> findBySchoolId(UUID schoolId);

    // ------------------------------------------------------------------ Platform User Management (Step 3.5)

    /**
     * Directory filter. {@code search}: a lower-case fragment matched against first name, last name, full
     * name and e-mail. {@code role}: the account type or an active assigned global role code. {@code lock}:
     * ANY, LOCKED (locked_until in the future) or UNLOCKED.
     */
    String SEARCH_WHERE = "u.platformRole IN :roles AND u.status IN :statuses "
            + "AND (CAST(:search AS string) IS NULL "
            + "     OR LOWER(u.email) LIKE CONCAT('%', CAST(:search AS string), '%') "
            + "     OR LOWER(u.firstName) LIKE CONCAT('%', CAST(:search AS string), '%') "
            + "     OR LOWER(u.lastName) LIKE CONCAT('%', CAST(:search AS string), '%') "
            + "     OR LOWER(CONCAT(u.firstName, ' ', u.lastName)) LIKE CONCAT('%', CAST(:search AS string), '%')) "
            + "AND (CAST(:role AS string) IS NULL OR CAST(u.platformRole AS string) = CAST(:role AS string) "
            + "     OR EXISTS (SELECT 1 FROM UserRoleAssignment a WHERE a.userId = u.id AND a.active = true "
            + "                AND a.role.code = CAST(:role AS string) AND a.role.schoolId IS NULL)) "
            + "AND (CAST(:lock AS string) = 'ANY' "
            + "     OR (CAST(:lock AS string) = 'LOCKED' AND u.lockedUntil IS NOT NULL AND u.lockedUntil > :now) "
            + "     OR (CAST(:lock AS string) = 'UNLOCKED' AND (u.lockedUntil IS NULL OR u.lockedUntil <= :now)))";

    /** Directory page: filtering, sorting and paging run in the database. */
    @Query(value = "SELECT u FROM PlatformUser u WHERE " + SEARCH_WHERE,
            countQuery = "SELECT COUNT(u) FROM PlatformUser u WHERE " + SEARCH_WHERE)
    Page<PlatformUser> search(@Param("roles") Collection<PlatformRole> roles,
                              @Param("statuses") Collection<UserStatus> statuses,
                              @Param("search") String search,
                              @Param("role") String role,
                              @Param("lock") String lock,
                              @Param("now") Instant now,
                              Pageable pageable);

    /** Number of accounts per status among the given account types (one grouped query). */
    @Query("SELECT u.status, COUNT(u) FROM PlatformUser u WHERE u.platformRole IN :roles GROUP BY u.status")
    List<Object[]> countByStatus(@Param("roles") Collection<PlatformRole> roles);

    @Query("SELECT COUNT(u) FROM PlatformUser u WHERE u.platformRole IN :roles "
            + "AND u.lockedUntil IS NOT NULL AND u.lockedUntil > :now")
    long countLocked(@Param("roles") Collection<PlatformRole> roles, @Param("now") Instant now);

    /**
     * Usable super users other than {@code excluded}: ACTIVE, not locked, holding an active super-user
     * role either as account type or through an effective assignment (platform accounts only: the only
     * scope a platform role takes effect on), and not denied any critical permission.
     */
    @Query(nativeQuery = true, value = "SELECT COUNT(*) FROM platform_user u "
            + "WHERE u.status = 'ACTIVE' AND (u.locked_until IS NULL OR u.locked_until <= now()) AND u.id <> :excluded "
            + "  AND (EXISTS (SELECT 1 FROM access_role r WHERE r.school_id IS NULL AND r.role_code = u.platform_role "
            + "               AND r.grants_all_permissions AND r.is_active) "
            + "       OR (u.platform_role IN ('PLATFORM_SUPER_ADMIN', 'PLATFORM_ADMIN', 'PLATFORM_STAFF') "
            + "           AND EXISTS (SELECT 1 FROM user_role_assignment a JOIN access_role r ON r.id = a.role_id "
            + "                       WHERE a.user_id = u.id AND a.is_active AND r.grants_all_permissions AND r.is_active "
            + "                         AND (a.valid_from IS NULL OR a.valid_from <= now()) "
            + "                         AND (a.valid_until IS NULL OR a.valid_until > now())))) "
            // A super user denied a critical permission (CriticalPermissions.CODES) cannot administer the platform.
            + "  AND NOT EXISTS (SELECT 1 FROM user_permission_override o JOIN access_permission p ON p.id = o.permission_id "
            + "                  WHERE o.user_id = u.id AND o.effect = 'DENY' AND (o.valid_until IS NULL OR o.valid_until > now()) "
            + "                    AND p.permission_code IN ('ACCESS_CONTROL_READ', 'ACCESS_CONTROL_MANAGE', 'USER_READ', 'USER_UPDATE'))")
    long countUsableSuperUsersExcept(@Param("excluded") UUID excluded);

    /**
     * Serializes changes that could remove a super user (transaction-scoped PostgreSQL advisory lock), so two
     * administrators cannot each disable the other in parallel and leave no usable super user.
     */
    @Query(nativeQuery = true, value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(:key)) AS locked")
    Integer lockSuperUserChanges(@Param("key") long key);

    /** Accounts of the given types holding a role, as account type or through an active assignment (role page). */
    @Query(value = "SELECT u FROM PlatformUser u WHERE u.platformRole IN :types AND u.status <> com.vidya.security.entity.UserStatus.DELETED "
            + "AND (CAST(u.platformRole AS string) = CAST(:code AS string) OR EXISTS (SELECT 1 FROM UserRoleAssignment a "
            + "     WHERE a.userId = u.id AND a.role.id = :roleId AND a.active = true))",
            countQuery = "SELECT COUNT(u) FROM PlatformUser u WHERE u.platformRole IN :types AND u.status <> com.vidya.security.entity.UserStatus.DELETED "
            + "AND (CAST(u.platformRole AS string) = CAST(:code AS string) OR EXISTS (SELECT 1 FROM UserRoleAssignment a "
            + "     WHERE a.userId = u.id AND a.role.id = :roleId AND a.active = true))")
    Page<PlatformUser> findRoleHolders(@Param("types") Collection<PlatformRole> types, @Param("roleId") UUID roleId,
                                       @Param("code") String code, Pageable pageable);

    /** Rows [platformRole, count] of non-deleted accounts per account type. */
    @Query("SELECT u.platformRole, COUNT(u) FROM PlatformUser u WHERE u.status <> com.vidya.security.entity.UserStatus.DELETED "
            + "GROUP BY u.platformRole")
    List<Object[]> countByAccountType();
}
