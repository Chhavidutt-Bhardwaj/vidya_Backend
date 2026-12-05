package com.vidya.security.access.service;

import com.vidya.security.access.AccessScope;
import com.vidya.security.access.CriticalPermissions;
import com.vidya.security.access.entity.AccessPermission;
import com.vidya.security.access.entity.AccessRole;
import com.vidya.security.access.repository.AccessRoleRepository;
import com.vidya.security.access.repository.UserRoleAssignmentRepository;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.repository.PlatformUserRepository;
import com.vidya.security.user.PlatformUserDetails;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The platform's "may this administrator change that access" rules, shared by Platform User Management and
 * Platform Access Management so both apply exactly the same checks. Nothing here throws from inside a
 * transactional call of another service, so callers can evaluate a rule without marking their transaction
 * rollback-only. The actor is always the authenticated principal.
 */
@Component
@RequiredArgsConstructor
public class AccessGrantRules {

    private final PlatformUserRepository userRepository;
    private final AccessRoleRepository roleRepository;
    private final UserRoleAssignmentRepository assignmentRepository;
    private final EffectiveAccessService effectiveAccessService;

    /** The authenticated platform user's id, or null. */
    public static UUID actorId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof PlatformUserDetails p ? p.getUserId() : null;
    }

    /** The authenticated user's effective access (from the principal, else resolved from the database). */
    public EffectiveAccess actor() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof PlatformUserDetails p) {
            if (p.getEffectiveAccess() != null) {
                return p.getEffectiveAccess();
            }
            return userRepository.findById(p.getUserId()).map(effectiveAccessService::getAccess)
                    .orElseThrow(() -> new AccessDeniedException("Authenticated user no longer exists"));
        }
        throw new AccessDeniedException("No authenticated user");
    }

    /** A super user may grant any role; anyone else only a non-super-user role whose every permission they hold. */
    public static boolean canGrant(AccessRole role, EffectiveAccess actor) {
        return actor.superUser() || (!role.isGrantsAllPermissions()
                && role.getPermissions().stream().map(AccessPermission::getCode).allMatch(actor::hasPermission));
    }

    /** Whether the actor may hand out this account type (same rule as {@code AccessControlService#requireActorCanGrantRole}). */
    public boolean canGrantAccountType(PlatformRole type, EffectiveAccess actor) {
        return roleRepository.findGlobalByCode(type.name()).filter(AccessRole::isActive)
                .map(r -> canGrant(r, actor)).orElse(false);
    }

    /**
     * Why the actor may not change this account's access or status, or null. Not their own account, not a
     * deleted one, and (for a non-super actor) not one with more authority than the actor could grant.
     */
    public String restriction(PlatformUser target, String ownAccountMessage) {
        if (target.getId().equals(actorId())) {
            return ownAccountMessage;
        }
        if (target.getStatus() == UserStatus.DELETED) {
            return "Deleted accounts cannot be changed.";
        }
        EffectiveAccess actor = actor();
        if (actor.superUser()) {
            return null;
        }
        if (!canGrantAccountType(target.getPlatformRole(), actor) || effectiveAccessService.resolveFresh(target).superUser()) {
            return "This account has more authority than you can grant, so you cannot change it.";
        }
        return null;
    }

    /**
     * Global roles the actor may assign to this account now: active, compatible with the account's scope,
     * not its account type, not already effectively assigned, and within the actor's own access.
     */
    public List<AccessRole> assignable(PlatformUser u) {
        Instant now = Instant.now();
        AccessScope scope = u.getPlatformRole().getScope();
        Set<UUID> held = assignmentRepository.findByUserIdWithRole(u.getId()).stream()
                .filter(a -> a.isEffective(now)).map(a -> a.getRole().getId()).collect(Collectors.toSet());
        EffectiveAccess actor = actor();
        return roleRepository.findAllGlobalWithPermissions().stream()
                .filter(AccessRole::isActive)
                .filter(r -> EffectiveAccessService.isScopeCompatible(scope, r.getScope()))
                .filter(r -> !r.getCode().equals(u.getPlatformRole().name()))
                .filter(r -> !held.contains(r.getId()))
                .filter(r -> canGrant(r, actor))
                .sorted(Comparator.comparing(AccessRole::getName, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    /**
     * Usable super user: can sign in, holds a super-user role and is not denied a critical permission.
     * Matches {@code PlatformUserRepository#countUsableSuperUsersExcept}.
     */
    public boolean isUsableSuperUser(PlatformUser u) {
        if (!SuperUserGuard.canSignIn(u)) {
            return false;
        }
        EffectiveAccess access = effectiveAccessService.resolveFresh(u);
        return access.superUser() && access.permissions().containsAll(CriticalPermissions.CODES);
    }
}
