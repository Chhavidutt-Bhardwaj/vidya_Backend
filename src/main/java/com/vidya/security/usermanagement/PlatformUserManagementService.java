package com.vidya.security.usermanagement;

import com.vidya.security.usermanagement.UserManagementViews.CreateCommand;
import com.vidya.security.usermanagement.UserManagementViews.Created;
import com.vidya.security.usermanagement.UserManagementViews.Detail;
import com.vidya.security.usermanagement.UserManagementViews.Overview;
import com.vidya.security.usermanagement.UserManagementViews.ProfileCommand;
import com.vidya.security.usermanagement.UserManagementViews.RoleOption;
import com.vidya.security.usermanagement.UserManagementViews.SearchCriteria;
import com.vidya.security.usermanagement.UserManagementViews.UserRow;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Platform User Management: the platform and community accounts directory, account creation, profile
 * changes, account status and lock, role assignment and session revocation.
 *
 * <p>Every method is authorized here ({@link UserManagementAccess}); the target account is always loaded
 * from the database by id and checked by the service: only platform and community accounts, never the
 * caller's own account, never an account with more authority than the caller could grant, never the last
 * usable Super Admin. The actor is the authenticated principal. Every change is recorded in {@code audit_log}
 * in the same transaction.
 */
public interface PlatformUserManagementService {

    @PreAuthorize(UserManagementAccess.READ)
    Overview overview();

    @PreAuthorize(UserManagementAccess.READ)
    Page<UserRow> search(SearchCriteria criteria, Pageable pageable);

    /** Global platform and community roles, for the directory's role filter. */
    @PreAuthorize(UserManagementAccess.READ)
    List<RoleOption> filterRoles();

    /** The account with this user code, when it is a platform or community account. */
    @PreAuthorize(UserManagementAccess.READ)
    Optional<Detail> findByCode(String userCode);

    /** Account types the caller may create (platform types the caller could grant). */
    @PreAuthorize(UserManagementAccess.CREATE)
    List<com.vidya.security.entity.PlatformRole> creatableTypes();

    @PreAuthorize(UserManagementAccess.CREATE)
    Created create(CreateCommand command);

    @PreAuthorize(UserManagementAccess.UPDATE)
    void updateProfile(UUID userId, ProfileCommand command);

    /**
     * Applies an account action. {@code lockFor} is required for LOCK (15 minutes to 365 days); {@code reason}
     * is required for actions that remove access. Returns the number of sessions ended.
     */
    @PreAuthorize(UserManagementAccess.UPDATE)
    int changeAccount(UUID userId, AccountAction action, String reason, Duration lockFor);

    /** Roles the caller may assign to this account now (active, compatible, not held, within the caller's own access). */
    @PreAuthorize(UserManagementAccess.ROLES_MANAGE)
    List<RoleOption> assignableRoles(UUID userId);

    @PreAuthorize(UserManagementAccess.ROLES_MANAGE)
    String assignRole(UUID userId, UUID roleId, String notes);

    @PreAuthorize(UserManagementAccess.ROLES_MANAGE)
    String revokeRole(UUID userId, UUID assignmentId);

    @PreAuthorize(UserManagementAccess.SESSIONS_MANAGE)
    void revokeSession(UUID userId, UUID sessionId);

    @PreAuthorize(UserManagementAccess.SESSIONS_MANAGE)
    int revokeAllSessions(UUID userId);
}
