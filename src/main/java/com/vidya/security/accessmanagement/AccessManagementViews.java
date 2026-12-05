package com.vidya.security.accessmanagement;

import com.vidya.security.access.AccessScope;
import com.vidya.security.access.entity.AccessPermission;
import com.vidya.security.access.entity.UserPermissionOverride;
import com.vidya.security.access.service.AccessExplanation;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.access.dto.UserRoleResponse;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Read models and commands of Platform Access Management. No password hash, token or secret is part of any. */
public final class AccessManagementViews {

    private AccessManagementViews() {
    }

    /** Role scopes the Access Management pages create roles in (no new scopes; school roles belong to schools). */
    public static final List<AccessScope> CREATABLE_ROLE_SCOPES = List.of(AccessScope.PLATFORM, AccessScope.COMMUNITY);

    // ------------------------------------------------------------------ overview

    public record Overview(long roles, long activeRoles, long permissions, long activePermissions, long usersWithRoles,
                           long overrides, long grantOverrides, long denyOverrides, List<Activity> recent) {
    }

    /** One audit row: {@code roleCode} or {@code userCode} identifies the subject when it still exists. */
    public record Activity(String kind, String subject, String roleCode, String userCode, String action,
                           String actorName, Instant at, Map<String, String> details) {
    }

    // ------------------------------------------------------------------ roles

    public record RoleCriteria(String search, AccessScope scope, Boolean active) {
    }

    public record RoleRow(UUID id, String code, String name, String description, AccessScope scope, boolean active,
                          boolean system, boolean superUser, long permissionCount, long holderCount) {
    }

    public record PermissionRow(UUID id, String code, String name, String description, String module,
                                AccessPermission.PermissionScope scope, boolean active, String featureCode,
                                long roleCount, boolean critical) {
    }

    public record PermissionGroup(String module, List<PermissionRow> permissions) {
    }

    public record Holder(String userCode, String fullName, String email, PlatformRole accountType, UserStatus status,
                         boolean viaAccountType) {
    }

    public record AuditEntry(String action, String actorName, Instant at, Map<String, String> details) {
    }

    /**
     * A global role. {@code restriction} says why the caller may not change it (null when they may);
     * {@code addable} are the permissions the caller may add; {@code protectedCodes} are the critical
     * permissions only a super user may remove from this (system) role.
     */
    public record RoleDetail(UUID id, String code, String name, String description, AccessScope scope, boolean active,
                             boolean system, boolean superUser, long version, Instant createdAt, Instant updatedAt,
                             String updatedByName, List<PermissionGroup> permissions, int permissionCount,
                             long holderCount, boolean schoolRole, String restriction, boolean deletable,
                             boolean canDeactivate, List<PermissionGroup> addable, Set<String> protectedCodes,
                             List<AuditEntry> history) {
        public boolean manageable() {
            return restriction == null;
        }
    }

    public record RoleCommand(String code, String name, String description, AccessScope scope) {
    }

    // ------------------------------------------------------------------ permissions

    public record PermissionCriteria(String search, String module, AccessPermission.PermissionScope scope) {
    }

    // ------------------------------------------------------------------ users

    public record UserSummary(UUID id, String userCode, String fullName, String email, PlatformRole accountType,
                              AccessScope scope, UserStatus status, boolean locked) {
    }

    public record RoleOption(UUID id, String code, String name, AccessScope scope, boolean superUserRole) {
    }

    public record PermissionOption(UUID id, String code, String name, String module) {
    }

    public record OverrideView(UUID id, String userCode, String userName, String permissionCode, String permissionName,
                               UserPermissionOverride.Effect effect, String reason, String createdByName,
                               Instant createdAt, Instant validUntil, boolean effective) {
    }

    /**
     * A user's roles and overrides. {@code restriction} says why the caller may not change them;
     * {@code assignable} / {@code overridable} are what the caller may add (the server checks again).
     */
    public record UserAccess(UserSummary user, String restriction, List<UserRoleResponse> roles,
                             Map<UUID, String> assignedByNames, List<OverrideView> overrides,
                             List<RoleOption> assignable, List<PermissionGroupOption> overridable,
                             List<AuditEntry> history) {
        public boolean manageable() {
            return restriction == null;
        }
    }

    public record PermissionGroupOption(String module, List<PermissionOption> permissions) {
    }

    public record UserExplanation(UserSummary user, AccessExplanation explanation) {
    }

    public record OverrideCriteria(String search, UserPermissionOverride.Effect effect) {
    }
}
