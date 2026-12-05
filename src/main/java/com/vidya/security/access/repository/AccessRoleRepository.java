package com.vidya.security.access.repository;

import com.vidya.security.access.entity.AccessRole;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.Collection;
import com.vidya.security.access.AccessScope;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import java.util.UUID;

public interface AccessRoleRepository extends JpaRepository<AccessRole, UUID> {

    @Query("SELECT r FROM AccessRole r WHERE r.code = :code AND r.schoolId IS NULL")
    Optional<AccessRole> findGlobalByCode(@Param("code") String code);

    Optional<AccessRole> findByCodeAndSchoolId(String code, UUID schoolId);

    @Query("SELECT r FROM AccessRole r WHERE r.schoolId IS NULL ORDER BY r.scope, r.code")
    List<AccessRole> findAllGlobal();

    /** Global roles with their permissions in one query (role pickers that check what the actor may grant). */
    @EntityGraph(attributePaths = "permissions")
    @Query("SELECT DISTINCT r FROM AccessRole r WHERE r.schoolId IS NULL ORDER BY r.scope, r.code")
    List<AccessRole> findAllGlobalWithPermissions();

    /** Roles a school may use: its own custom roles plus global roles of school scope. */
    @Query("SELECT r FROM AccessRole r WHERE r.schoolId = :schoolId "
            + "OR (r.schoolId IS NULL AND r.scope IN (com.vidya.security.access.AccessScope.SCHOOL, "
            + "com.vidya.security.access.AccessScope.SCHOOL_PORTAL)) ORDER BY r.schoolId NULLS FIRST, r.code")
    List<AccessRole> findAvailableForSchool(@Param("schoolId") UUID schoolId);

    @EntityGraph(attributePaths = "permissions")
    @Query("SELECT r FROM AccessRole r WHERE r.id = :id")
    Optional<AccessRole> findWithPermissionsById(@Param("id") UUID id);

    /** Global roles for the Access Management directory: search, scope and status filters, paged in the database. */
    @Query(value = "SELECT r FROM AccessRole r WHERE r.schoolId IS NULL AND r.scope IN :scopes AND r.active IN :active "
            + "AND (CAST(:search AS string) IS NULL OR LOWER(r.code) LIKE CONCAT('%', CAST(:search AS string), '%') "
            + "     OR LOWER(r.name) LIKE CONCAT('%', CAST(:search AS string), '%') "
            + "     OR LOWER(COALESCE(r.description, '')) LIKE CONCAT('%', CAST(:search AS string), '%'))",
            countQuery = "SELECT COUNT(r) FROM AccessRole r WHERE r.schoolId IS NULL AND r.scope IN :scopes AND r.active IN :active "
            + "AND (CAST(:search AS string) IS NULL OR LOWER(r.code) LIKE CONCAT('%', CAST(:search AS string), '%') "
            + "     OR LOWER(r.name) LIKE CONCAT('%', CAST(:search AS string), '%') "
            + "     OR LOWER(COALESCE(r.description, '')) LIKE CONCAT('%', CAST(:search AS string), '%'))")
    Page<AccessRole> searchGlobal(@Param("scopes") Collection<AccessScope> scopes, @Param("active") Collection<Boolean> active,
                                  @Param("search") String search, Pageable pageable);

    /** Global role with its permissions, by code. */
    @EntityGraph(attributePaths = "permissions")
    @Query("SELECT r FROM AccessRole r WHERE r.code = :code AND r.schoolId IS NULL")
    Optional<AccessRole> findGlobalWithPermissionsByCode(@Param("code") String code);

    /** Rows [roleId, permissionCount] for the given roles (one query for a directory page). */
    @Query("SELECT r.id, COUNT(p) FROM AccessRole r JOIN r.permissions p WHERE r.id IN :ids GROUP BY r.id")
    List<Object[]> countPermissionsByRoleIds(@Param("ids") Collection<UUID> ids);

    /** Rows [permissionId, roleCount]: how many roles (global or school) grant each permission. */
    @Query("SELECT p.id, COUNT(r) FROM AccessRole r JOIN r.permissions p WHERE p.id IN :ids GROUP BY p.id")
    List<Object[]> countRolesByPermissionIds(@Param("ids") Collection<UUID> ids);

    @Query("SELECT COUNT(r) FROM AccessRole r WHERE r.schoolId IS NULL")
    long countGlobal();

    @Query("SELECT COUNT(r) FROM AccessRole r WHERE r.schoolId IS NULL AND r.active = true")
    long countGlobalActive();
}
