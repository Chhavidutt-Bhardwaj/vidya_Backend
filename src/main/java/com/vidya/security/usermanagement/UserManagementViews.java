package com.vidya.security.usermanagement;

import com.vidya.security.access.AccessScope;
import com.vidya.security.access.dto.PermissionOverrideResponse;
import com.vidya.security.access.dto.UserRoleResponse;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.session.entity.LoginEventType;
import com.vidya.security.session.entity.SessionStatus;

import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Read models of Platform User Management. None of them carries a password hash, a token, a refresh token or
 * a session secret; user-facing identifiers are user codes, never database ids.
 */
public final class UserManagementViews {

    /**
     * Account types managed here: platform and community accounts (not tied to a school). School accounts
     * belong to their school and are managed through School Management and the school's own access pages.
     */
    public static final Set<PlatformRole> MANAGED_TYPES = Arrays.stream(PlatformRole.values())
            .filter(r -> r.getScope() == AccessScope.PLATFORM || r.getScope() == AccessScope.COMMUNITY)
            .collect(Collectors.toUnmodifiableSet());

    /**
     * Account types that can be created here: platform accounts only. Community accounts are created with
     * their community membership by the community module; school accounts by their school. Creating a
     * PLATFORM_SUPER_ADMIN additionally requires a super user (same rule as assigning the super-user role).
     */
    public static final Set<PlatformRole> CREATABLE_TYPES = Set.copyOf(EnumSet.of(
            PlatformRole.PLATFORM_ADMIN, PlatformRole.PLATFORM_STAFF, PlatformRole.PLATFORM_SUPER_ADMIN));

    public enum LockFilter { ANY, LOCKED, UNLOCKED }

    public record SearchCriteria(String search, Set<PlatformRole> accountTypes, Set<UserStatus> statuses,
                                 String roleCode, LockFilter lock) {
    }

    public record Overview(long total, Map<UserStatus, Long> byStatus, long locked) {
    }

    public record UserRow(String userCode, String fullName, String email, PlatformRole accountType, AccessScope scope,
                          UserStatus status, boolean locked, Instant lockedUntil, Instant lastLoginAt, Instant createdAt,
                          List<String> roles) {
    }

    public record RoleOption(UUID id, String code, String name, AccessScope scope, boolean superUserRole) {
    }

    public record Profile(String userCode, String firstName, String lastName, String fullName, String email, String phone,
                          PlatformRole accountType, AccessScope scope, UserStatus status, boolean locked,
                          Instant lockedUntil, int failedLoginAttempts, Instant lastLoginAt, Instant createdAt,
                          String createdByName, Instant updatedAt, String updatedByName, long version) {
    }

    /** Roles, effective permissions and overrides (shown with ACCESS_CONTROL_READ). */
    public record AccessView(boolean superUser, List<UserRoleResponse> roles, List<String> permissions,
                             List<PermissionOverrideResponse> overrides, Map<UUID, String> assignedByNames) {
    }

    /** One session. {@code id} is only used as the target of the revoke form. */
    public record SessionView(UUID id, SessionStatus status, boolean active, String ipAddress, String deviceType,
                              String browser, String operatingSystem, Instant createdAt, Instant lastSeenAt,
                              Instant expiresAt, Instant endedAt, String endReason) {
    }

    public record LoginEvent(LoginEventType eventType, String failureReason, String ipAddress, String deviceType,
                             String browser, String operatingSystem, Instant occurredAt) {
    }

    /** An audit_log entry about the account; details are limited to {@link #AUDIT_DETAIL_KEYS}. */
    public record AuditEntry(String action, String actorName, Instant at, Map<String, String> details) {
    }

    /** Audit values that may be displayed (no e-mail addresses, IPs, tokens or free-form request data). */
    public static final Set<String> AUDIT_DETAIL_KEYS = Set.of("status", "accountType", "userCode", "locked",
            "lockedUntil", "reason", "roleAssigned", "roleRevoked", "sessionsEnded", "sessionRevoked", "fields",
            "emailChanged", "overrideSet", "overrideRemoved", "effect", "validUntil");

    /**
     * Everything the profile page shows. {@code restriction} is null when the viewer may change this account,
     * otherwise the reason they may not (own account, deleted account, more authority than they hold).
     * Sections are null when the viewer lacks the permission to read them.
     */
    public record Detail(UUID id, Profile profile, boolean self, String restriction, AccountAction.Facts facts,
                         List<AccountAction> actions, AccessView access, List<SessionView> sessions,
                         List<LoginEvent> logins, List<AuditEntry> audit) {

        public boolean manageable() {
            return restriction == null;
        }
    }

    public record CreateCommand(String firstName, String lastName, String email, String phone, PlatformRole accountType) {
    }

    public record ProfileCommand(String firstName, String lastName, String email, String phone, long version) {
    }

    /** Result of a creation; the temporary password is returned once and never stored in clear. */
    public record Created(String userCode, String email, String temporaryPassword) {
    }

    private UserManagementViews() {
    }
}
