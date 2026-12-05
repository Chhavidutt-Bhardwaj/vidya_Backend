package com.vidya.security.access.repository;

import com.vidya.security.access.entity.AccessPermission;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import java.util.UUID;

public interface AccessPermissionRepository extends JpaRepository<AccessPermission, UUID> {

    Optional<AccessPermission> findByCode(String code);

    boolean existsByCode(String code);

    List<AccessPermission> findByCodeIn(Collection<String> codes);

    List<AccessPermission> findByActiveTrue();

    List<AccessPermission> findAllByOrderByModuleCodeAscCodeAsc();

    /** Active permissions granted by any of the given (active) roles. */
    @Query("SELECT DISTINCT p FROM AccessRole r JOIN r.permissions p "
            + "WHERE r.id IN :roleIds AND r.active = true AND p.active = true")
    List<AccessPermission> findActiveGrantedByRoles(@Param("roleIds") Collection<UUID> roleIds);

    /** Active grants of the given roles as rows [roleName, permissionCode] (for explaining effective access). */
    @Query("SELECT r.name, p.code FROM AccessRole r JOIN r.permissions p "
            + "WHERE r.id IN :roleIds AND r.active = true AND p.active = true ORDER BY r.name")
    List<Object[]> findActiveGrantPairs(@Param("roleIds") Collection<UUID> roleIds);

    /** Matrix cells of the given permission codes, as rows [sectionCode, actionCode]. */
    @Query("SELECT c.sectionCode, c.actionCode FROM AccessPermission p JOIN p.matrixCells c "
            + "WHERE p.code IN :codes AND p.active = true")
    List<Object[]> findMatrixCellsByCodes(@Param("codes") Collection<String> codes);

    /** Permission catalogue: text, module and scope filters, paged in the database. */
    @Query(value = "SELECT p FROM AccessPermission p WHERE p.scope IN :scopes "
            + "AND (CAST(:module AS string) IS NULL OR p.moduleCode = CAST(:module AS string)) "
            + "AND (CAST(:search AS string) IS NULL OR LOWER(p.code) LIKE CONCAT('%', CAST(:search AS string), '%') "
            + "     OR LOWER(p.name) LIKE CONCAT('%', CAST(:search AS string), '%') "
            + "     OR LOWER(COALESCE(p.description, '')) LIKE CONCAT('%', CAST(:search AS string), '%'))",
            countQuery = "SELECT COUNT(p) FROM AccessPermission p WHERE p.scope IN :scopes "
            + "AND (CAST(:module AS string) IS NULL OR p.moduleCode = CAST(:module AS string)) "
            + "AND (CAST(:search AS string) IS NULL OR LOWER(p.code) LIKE CONCAT('%', CAST(:search AS string), '%') "
            + "     OR LOWER(p.name) LIKE CONCAT('%', CAST(:search AS string), '%') "
            + "     OR LOWER(COALESCE(p.description, '')) LIKE CONCAT('%', CAST(:search AS string), '%'))")
    Page<AccessPermission> search(@Param("scopes") Collection<AccessPermission.PermissionScope> scopes,
                                  @Param("module") String module, @Param("search") String search, Pageable pageable);

    @Query("SELECT DISTINCT p.moduleCode FROM AccessPermission p ORDER BY p.moduleCode")
    List<String> findModuleCodes();

    long countByActiveTrue();
}
