package com.vidya.master.audit.repository;

import com.vidya.master.audit.entity.AuditLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface AuditLogRepository extends JpaRepository<AuditLog, UUID> {

    Page<AuditLog> findByEntityTypeAndEntityIdOrderByCreatedAtDesc(String entityType, UUID entityId, Pageable pageable);

    List<AuditLog> findByPerformedByOrderByCreatedAtDesc(UUID performedBy);

    List<AuditLog> findByCorrelationId(String correlationId);

    /**
     * Recent access-management activity: role and permission changes, and role assignment / override changes
     * recorded on platform users.
     */
    @Query(nativeQuery = true, value = "SELECT * FROM audit_log WHERE entity_type IN ('ACCESS_ROLE', 'ACCESS_PERMISSION') "
            + "OR (entity_type = 'PLATFORM_USER' AND jsonb_exists_any(new_value, "
            + "    ARRAY['roleAssigned', 'roleRevoked', 'overrideSet', 'overrideRemoved'])) "
            + "ORDER BY created_at DESC LIMIT :limit")
    List<AuditLog> findRecentAccessActivity(@Param("limit") int limit);

    /** Access changes (role assignments and permission overrides) recorded on one platform user, newest first. */
    @Query(nativeQuery = true, value = "SELECT * FROM audit_log WHERE entity_type = 'PLATFORM_USER' AND entity_id = :userId "
            + "AND jsonb_exists_any(new_value, ARRAY['roleAssigned', 'roleRevoked', 'overrideSet', 'overrideRemoved']) "
            + "ORDER BY created_at DESC LIMIT :limit")
    List<AuditLog> findUserAccessHistory(@Param("userId") java.util.UUID userId, @Param("limit") int limit);

    /** Whether an entry of this entity has new values containing all of {@code valuesJson} (JSON object, {@code @>}). */
    @Query(nativeQuery = true, value = "SELECT EXISTS (SELECT 1 FROM audit_log WHERE entity_type = :entityType "
            + "AND entity_id = :entityId AND new_value @> CAST(:valuesJson AS jsonb))")
    boolean existsEntryWithValues(@Param("entityType") String entityType, @Param("entityId") UUID entityId,
                                  @Param("valuesJson") String valuesJson);
}
