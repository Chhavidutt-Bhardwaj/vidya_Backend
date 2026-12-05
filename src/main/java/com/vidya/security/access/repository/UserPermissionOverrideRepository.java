package com.vidya.security.access.repository;

import com.vidya.security.access.entity.UserPermissionOverride;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.Collection;
import com.vidya.security.entity.PlatformRole;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import java.util.UUID;

public interface UserPermissionOverrideRepository extends JpaRepository<UserPermissionOverride, UUID> {

    @Query("SELECT o FROM UserPermissionOverride o JOIN FETCH o.permission WHERE o.userId = :userId")
    List<UserPermissionOverride> findByUserIdWithPermission(@Param("userId") UUID userId);

    Optional<UserPermissionOverride> findByUserIdAndPermissionId(UUID userId, UUID permissionId);

    /** Overrides on accounts of the given types (directory), with effect and text filters, paged. */
    @Query(value = "SELECT o FROM UserPermissionOverride o JOIN FETCH o.permission p, PlatformUser u "
            + "WHERE u.id = o.userId AND u.platformRole IN :types AND o.effect IN :effects "
            + "AND (CAST(:search AS string) IS NULL OR LOWER(p.code) LIKE CONCAT('%', CAST(:search AS string), '%') "
            + "     OR LOWER(u.email) LIKE CONCAT('%', CAST(:search AS string), '%') "
            + "     OR LOWER(CONCAT(u.firstName, ' ', u.lastName)) LIKE CONCAT('%', CAST(:search AS string), '%'))",
            countQuery = "SELECT COUNT(o) FROM UserPermissionOverride o JOIN o.permission p, PlatformUser u "
            + "WHERE u.id = o.userId AND u.platformRole IN :types AND o.effect IN :effects "
            + "AND (CAST(:search AS string) IS NULL OR LOWER(p.code) LIKE CONCAT('%', CAST(:search AS string), '%') "
            + "     OR LOWER(u.email) LIKE CONCAT('%', CAST(:search AS string), '%') "
            + "     OR LOWER(CONCAT(u.firstName, ' ', u.lastName)) LIKE CONCAT('%', CAST(:search AS string), '%'))")
    Page<UserPermissionOverride> search(@Param("types") Collection<PlatformRole> types,
                                        @Param("effects") Collection<UserPermissionOverride.Effect> effects,
                                        @Param("search") String search, Pageable pageable);

    /** Rows [effect, count] of overrides on accounts of the given types. */
    @Query("SELECT o.effect, COUNT(o) FROM UserPermissionOverride o, PlatformUser u "
            + "WHERE u.id = o.userId AND u.platformRole IN :types GROUP BY o.effect")
    List<Object[]> countByEffect(@Param("types") Collection<PlatformRole> types);
}
