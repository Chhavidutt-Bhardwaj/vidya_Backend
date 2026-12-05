package com.vidya.security.accessmanagement;

import com.vidya.security.access.dto.AssignRoleRequest;
import com.vidya.security.access.dto.PermissionOverrideRequest;
import com.vidya.security.access.dto.PermissionOverrideResponse;
import com.vidya.security.access.dto.PermissionRequest;
import com.vidya.security.access.dto.PermissionResponse;
import com.vidya.security.access.dto.RoleRequest;
import com.vidya.security.access.dto.RoleResponse;
import com.vidya.security.access.dto.UserRoleResponse;
import com.vidya.security.access.entity.UserPermissionOverride;
import com.vidya.security.accessmanagement.AccessManagementViews.OverrideCriteria;
import com.vidya.security.accessmanagement.AccessManagementViews.OverrideView;
import com.vidya.security.accessmanagement.AccessManagementViews.Overview;
import com.vidya.security.accessmanagement.AccessManagementViews.PermissionCriteria;
import com.vidya.security.accessmanagement.AccessManagementViews.PermissionRow;
import com.vidya.security.accessmanagement.AccessManagementViews.RoleCommand;
import com.vidya.security.accessmanagement.AccessManagementViews.RoleCriteria;
import com.vidya.security.accessmanagement.AccessManagementViews.RoleDetail;
import com.vidya.security.accessmanagement.AccessManagementViews.RoleRow;
import com.vidya.security.accessmanagement.AccessManagementViews.UserAccess;
import com.vidya.security.accessmanagement.AccessManagementViews.UserExplanation;
import com.vidya.security.accessmanagement.AccessManagementViews.Holder;
import com.vidya.security.usermanagement.UserManagementViews;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Platform Access Management: the platform's roles, the permission catalogue, user role assignments,
 * per-user permission overrides and effective-access inspection, for the web pages and the
 * {@code /api/v1/admin/access} API.
 *
 * <p>Every method is authorized here ({@link AccessManagementAccess}: database permission + platform
 * account). Business rules stay in {@code AccessControlService} and effective access in
 * {@code EffectiveAccessService}; this service adds the platform protections (nobody changes their own
 * access, nobody touches an account with more authority than they could grant, critical permissions and
 * system roles are kept, the last usable Super Admin is kept) and records every change in {@code audit_log}
 * in the same transaction, with the authenticated user as the actor. Entities are always loaded on the server.
 */
public interface PlatformAccessManagementService {

    // ------------------------------------------------------------------ read (pages)

    @PreAuthorize(AccessManagementAccess.READ)
    Overview overview();

    @PreAuthorize(AccessManagementAccess.READ)
    Page<RoleRow> roles(RoleCriteria criteria, Pageable pageable);

    @PreAuthorize(AccessManagementAccess.READ)
    Optional<RoleDetail> role(String code);

    /** Platform and community accounts holding the role (school accounts are counted, not listed). */
    @PreAuthorize(AccessManagementAccess.READ)
    Page<Holder> roleHolders(UUID roleId, Pageable pageable);

    @PreAuthorize(AccessManagementAccess.READ)
    Page<PermissionRow> permissions(PermissionCriteria criteria, Pageable pageable);

    @PreAuthorize(AccessManagementAccess.READ)
    List<String> permissionModules();

    @PreAuthorize(AccessManagementAccess.READ)
    Page<UserManagementViews.UserRow> users(UserManagementViews.SearchCriteria criteria, Pageable pageable);

    @PreAuthorize(AccessManagementAccess.READ)
    Optional<UserAccess> user(String userCode);

    @PreAuthorize(AccessManagementAccess.READ)
    Optional<UserExplanation> explain(String userCode);

    @PreAuthorize(AccessManagementAccess.READ)
    Page<OverrideView> overrides(OverrideCriteria criteria, Pageable pageable);

    // ------------------------------------------------------------------ manage (pages)

    /** Creates a global PLATFORM or COMMUNITY role without permissions; returns its code. */
    @PreAuthorize(AccessManagementAccess.MANAGE)
    String createRole(RoleCommand command);

    @PreAuthorize(AccessManagementAccess.MANAGE)
    void renameRole(UUID roleId, String name, String description, long version);

    @PreAuthorize(AccessManagementAccess.MANAGE)
    void setRoleActive(UUID roleId, boolean active, long version);

    /** Adds permissions (ids loaded on the server; each must be one the caller may add). Returns how many. */
    @PreAuthorize(AccessManagementAccess.MANAGE)
    int addRolePermissions(UUID roleId, Set<UUID> permissionIds);

    /** Removes one permission; returns its code. */
    @PreAuthorize(AccessManagementAccess.MANAGE)
    String removeRolePermission(UUID roleId, UUID permissionId);

    @PreAuthorize(AccessManagementAccess.MANAGE)
    void deleteRole(UUID roleId);

    /** Assigns a global role to a platform or community account; returns the role name. */
    @PreAuthorize(AccessManagementAccess.MANAGE)
    String assignRole(UUID userId, UUID roleId, Instant validUntil, String notes);

    @PreAuthorize(AccessManagementAccess.MANAGE)
    String revokeRole(UUID userId, UUID assignmentId);

    /** Creates or replaces the user's override of a permission; returns the permission code. */
    @PreAuthorize(AccessManagementAccess.MANAGE)
    String setOverride(UUID userId, UUID permissionId, UserPermissionOverride.Effect effect, String reason, Instant validUntil);

    @PreAuthorize(AccessManagementAccess.MANAGE)
    String removeOverride(UUID userId, UUID overrideId);

    // ------------------------------------------------------------------ REST API (/api/v1/admin/access)

    @PreAuthorize(AccessManagementAccess.API_READ)
    List<PermissionResponse> apiListPermissions();

    @PreAuthorize(AccessManagementAccess.API_READ)
    List<RoleResponse> apiListRoles(boolean includePermissions);

    @PreAuthorize(AccessManagementAccess.API_READ)
    RoleResponse apiGetRole(UUID roleId);

    @PreAuthorize(AccessManagementAccess.API_READ)
    List<UserRoleResponse> apiListUserRoles(UUID userId);

    @PreAuthorize(AccessManagementAccess.API_READ)
    List<PermissionOverrideResponse> apiListOverrides(UUID userId);

    @PreAuthorize(AccessManagementAccess.API_READ)
    com.vidya.security.access.dto.EffectiveAccessResponse apiEffectiveAccess(UUID userId);

    @PreAuthorize(AccessManagementAccess.API_MANAGE)
    void apiEvictCache();

    @PreAuthorize(AccessManagementAccess.API_MANAGE)
    PermissionResponse apiCreatePermission(PermissionRequest request);

    @PreAuthorize(AccessManagementAccess.API_MANAGE)
    PermissionResponse apiUpdatePermission(UUID permissionId, PermissionRequest request);

    @PreAuthorize(AccessManagementAccess.API_MANAGE)
    RoleResponse apiCreateRole(RoleRequest request);

    @PreAuthorize(AccessManagementAccess.API_MANAGE)
    RoleResponse apiUpdateRole(UUID roleId, RoleRequest request);

    @PreAuthorize(AccessManagementAccess.API_MANAGE)
    RoleResponse apiReplaceRolePermissions(UUID roleId, Set<String> codes);

    @PreAuthorize(AccessManagementAccess.API_MANAGE)
    RoleResponse apiAddRolePermissions(UUID roleId, Set<String> codes);

    @PreAuthorize(AccessManagementAccess.API_MANAGE)
    RoleResponse apiRemoveRolePermission(UUID roleId, String code);

    @PreAuthorize(AccessManagementAccess.API_MANAGE)
    void apiDeleteRole(UUID roleId);

    @PreAuthorize(AccessManagementAccess.API_MANAGE)
    UserRoleResponse apiAssignRole(UUID userId, AssignRoleRequest request);

    @PreAuthorize(AccessManagementAccess.API_MANAGE)
    void apiRemoveAssignment(UUID userId, UUID assignmentId);

    @PreAuthorize(AccessManagementAccess.API_MANAGE)
    PermissionOverrideResponse apiUpsertOverride(UUID userId, PermissionOverrideRequest request);

    @PreAuthorize(AccessManagementAccess.API_MANAGE)
    void apiDeleteOverride(UUID userId, UUID overrideId);
}
