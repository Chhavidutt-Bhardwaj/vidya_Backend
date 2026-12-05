package com.vidya.security.usermanagement;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vidya.common.api.ApiResponseCode;
import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.common.util.CodeGenerator;
import com.vidya.master.audit.entity.AuditLog;
import com.vidya.master.audit.repository.AuditLogRepository;
import com.vidya.master.audit.service.AdminAuditService;
import com.vidya.security.access.AccessScope;
import com.vidya.security.access.account.SchoolAccountService;
import com.vidya.security.access.dto.AssignRoleRequest;
import com.vidya.security.access.dto.EffectiveAccessResponse;
import com.vidya.security.access.dto.UserRoleResponse;
import com.vidya.security.access.entity.AccessPermission;
import com.vidya.security.access.entity.AccessRole;
import com.vidya.security.access.entity.UserRoleAssignment;
import com.vidya.security.access.repository.AccessRoleRepository;
import com.vidya.security.access.repository.UserRoleAssignmentRepository;
import com.vidya.security.access.service.AccessChangedEvent;
import com.vidya.security.access.service.AccessControlService;
import com.vidya.security.access.service.EffectiveAccess;
import com.vidya.security.access.service.EffectiveAccessService;
import com.vidya.security.access.service.AccessGrantRules;
import com.vidya.security.access.service.SuperUserGuard;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.repository.PlatformUserRepository;
import com.vidya.security.session.entity.SessionStatus;
import com.vidya.security.session.entity.UserSession;
import com.vidya.security.session.repository.UserSessionRepository;
import com.vidya.security.session.service.LoginHistoryService;
import com.vidya.security.session.service.SessionService;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.security.usermanagement.UserManagementViews.AccessView;
import com.vidya.security.usermanagement.UserManagementViews.AuditEntry;
import com.vidya.security.usermanagement.UserManagementViews.CreateCommand;
import com.vidya.security.usermanagement.UserManagementViews.Created;
import com.vidya.security.usermanagement.UserManagementViews.Detail;
import com.vidya.security.usermanagement.UserManagementViews.LoginEvent;
import com.vidya.security.usermanagement.UserManagementViews.Overview;
import com.vidya.security.usermanagement.UserManagementViews.Profile;
import com.vidya.security.usermanagement.UserManagementViews.ProfileCommand;
import com.vidya.security.usermanagement.UserManagementViews.RoleOption;
import com.vidya.security.usermanagement.UserManagementViews.SearchCriteria;
import com.vidya.security.usermanagement.UserManagementViews.SessionView;
import com.vidya.security.usermanagement.UserManagementViews.UserRow;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(transactionManager = "masterTransactionManager")
public class PlatformUserManagementServiceImpl implements PlatformUserManagementService {

    static final String AUDIT_ENTITY = "PLATFORM_USER";
    static final Duration MIN_LOCK = Duration.ofMinutes(15);
    static final Duration MAX_LOCK = Duration.ofDays(365);
    static final int MAX_NAME = 100;
    static final int MAX_EMAIL = 254;
    static final int MAX_REASON = 500;

    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]{1,64}@[^\\s@]{1,190}\\.[^\\s@]{2,}$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9 ()-]{7,20}$");
    private static final int RECENT_SESSIONS = 20;
    private static final int RECENT_LOGINS = 20;
    private static final int RECENT_AUDIT = 30;

    private final PlatformUserRepository userRepository;
    private final UserRoleAssignmentRepository assignmentRepository;
    private final AccessRoleRepository roleRepository;
    private final UserSessionRepository sessionRepository;
    private final AuditLogRepository auditLogRepository;
    private final LoginHistoryService loginHistoryService;
    private final SessionService sessionService;
    private final AccessControlService accessControlService;
    private final EffectiveAccessService effectiveAccessService;
    private final SuperUserGuard superUserGuard;
    private final AccessGrantRules grantRules;
    private final PlatformUserDirectory directory;
    private final AdminAuditService auditService;
    private final PasswordEncoder passwordEncoder;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    // ================================================================== read

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public Overview overview() {
        Map<UserStatus, Long> byStatus = new EnumMap<>(UserStatus.class);
        for (UserStatus s : UserStatus.values()) {
            byStatus.put(s, 0L);
        }
        long total = 0;
        for (Object[] row : userRepository.countByStatus(UserManagementViews.MANAGED_TYPES)) {
            long n = ((Number) row[1]).longValue();
            byStatus.put((UserStatus) row[0], n);
            total += n;
        }
        return new Overview(total, byStatus, userRepository.countLocked(UserManagementViews.MANAGED_TYPES, Instant.now()));
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public Page<UserRow> search(SearchCriteria c, Pageable pageable) {
        return directory.search(c, pageable);
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public List<RoleOption> filterRoles() {
        return roleRepository.findAllGlobal().stream()
                .filter(r -> r.getScope() == AccessScope.PLATFORM || r.getScope() == AccessScope.COMMUNITY)
                .map(PlatformUserManagementServiceImpl::option)
                .toList();
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public Optional<Detail> findByCode(String userCode) {
        if (userCode == null || userCode.isBlank()) {
            return Optional.empty();
        }
        Optional<PlatformUser> found = userRepository.findByUserCode(userCode.strip())
                .filter(u -> UserManagementViews.MANAGED_TYPES.contains(u.getPlatformRole()));
        return found.map(this::detail);
    }

    private Detail detail(PlatformUser u) {
        Instant now = Instant.now();
        Set<UUID> people = new HashSet<>();
        if (u.getCreatedBy() != null) {
            people.add(u.getCreatedBy());
        }
        if (u.getUpdatedBy() != null) {
            people.add(u.getUpdatedBy());
        }

        AccessView access = null;
        List<UserRoleResponse> roles = List.of();
        EffectiveAccess effective = null;
        if (hasAuthority("ACCESS_CONTROL_READ")) {
            EffectiveAccessResponse e = accessControlService.effectiveAccess(u.getId(), null);
            roles = e.roleAssignments();
            roles.stream().map(UserRoleResponse::assignedBy).filter(Objects::nonNull).forEach(people::add);
            access = new AccessView(e.superUser(), roles, e.permissions().stream().sorted().toList(),
                    accessControlService.listOverrides(u.getId()), Map.of());
        }

        List<SessionView> sessions = null;
        List<LoginEvent> logins = null;
        if (hasAuthority("SESSION_READ")) {
            sessions = sessionRepository.findByUserIdOrderByCreatedAtDesc(u.getId(), PageRequest.of(0, RECENT_SESSIONS))
                    .stream().map(s -> session(s, now)).toList();
            logins = loginHistoryService.forUser(u.getId(), PageRequest.of(0, RECENT_LOGINS)).getContent().stream()
                    .map(h -> new LoginEvent(h.eventType(), h.failureReason(), h.ipAddress(), h.deviceType(),
                            h.browser(), h.operatingSystem(), h.occurredAt()))
                    .toList();
        }

        List<AuditLog> auditRows = List.of();
        if (hasAuthority("AUDIT_READ")) {
            auditRows = auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(AUDIT_ENTITY, u.getId(),
                    PageRequest.of(0, RECENT_AUDIT)).getContent();
            auditRows.stream().map(AuditLog::getPerformedBy).filter(Objects::nonNull).forEach(people::add);
        }

        Map<UUID, String> names = names(people);
        if (access != null) {
            access = new AccessView(access.superUser(), access.roles(), access.permissions(), access.overrides(), names);
        }
        List<AuditEntry> audit = null;
        if (hasAuthority("AUDIT_READ")) {
            audit = auditRows.stream().map(a -> new AuditEntry(a.getAction(),
                    a.getPerformedBy() == null ? "System" : names.getOrDefault(a.getPerformedBy(), "Unknown user"),
                    a.getCreatedAt(), auditDetails(a))).toList();
        }

        boolean locked = u.getLockedUntil() != null && u.getLockedUntil().isAfter(now);
        Profile profile = new Profile(u.getUserCode(), u.getFirstName(), u.getLastName(), u.getFullName(), u.getEmail(),
                u.getPhone(), u.getPlatformRole(), u.getPlatformRole().getScope(), u.getStatus(), locked,
                locked ? u.getLockedUntil() : null, u.getFailedLoginAttempts(), u.getLastLoginAt(), u.getCreatedAt(),
                u.getCreatedBy() == null ? null : names.get(u.getCreatedBy()), u.getUpdatedAt(),
                u.getUpdatedBy() == null ? null : names.get(u.getUpdatedBy()), u.getVersion() == null ? 0 : u.getVersion());
        AccountAction.Facts facts = new AccountAction.Facts(u.getStatus(), locked);
        String restriction = restriction(u);
        boolean self = u.getId().equals(actorId());
        return new Detail(u.getId(), profile, self, restriction, facts,
                restriction == null ? AccountAction.applicable(facts) : List.of(), access, sessions, logins, audit);
    }

    // ================================================================== create

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public List<PlatformRole> creatableTypes() {
        List<PlatformRole> result = new ArrayList<>();
        for (PlatformRole type : List.of(PlatformRole.PLATFORM_STAFF, PlatformRole.PLATFORM_ADMIN, PlatformRole.PLATFORM_SUPER_ADMIN)) {
            if (canGrantAccountType(type)) {
                result.add(type);
            }
        }
        return result;
    }

    @Override
    public Created create(CreateCommand cmd) {
        PlatformRole type = cmd.accountType();
        if (type == null || !UserManagementViews.CREATABLE_TYPES.contains(type)) {
            throw new BusinessException(ApiResponseCode.VALIDATION_ERROR, "Choose a platform account type.");
        }
        // The new account must not hold more than its creator could grant (only a super user creates a Super Admin).
        accessControlService.requireActorCanGrantRole(type.name());
        String first = requiredName(cmd.firstName(), "First name");
        String last = requiredName(cmd.lastName(), "Last name");
        String email = email(cmd.email());
        String phone = phone(cmd.phone());
        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw new DuplicateResourceException("An account with this e-mail address already exists.");
        }
        String temporaryPassword = SchoolAccountService.temporaryPassword();
        PlatformUser user = new PlatformUser(CodeGenerator.userCode(), email, passwordEncoder.encode(temporaryPassword),
                first, last, phone, type);
        user = userRepository.saveAndFlush(user);
        auditService.record(AUDIT_ENTITY, user.getId(), AdminAuditService.Action.CREATE, null,
                AdminAuditService.values("userCode", user.getUserCode(), "accountType", type, "status", user.getStatus()));
        log.info("Platform account {} ({}) created by {}", user.getUserCode(), type, actorId());
        return new Created(user.getUserCode(), user.getEmail(), temporaryPassword);
    }

    // ================================================================== profile

    @Override
    public void updateProfile(UUID userId, ProfileCommand cmd) {
        PlatformUser u = loadManaged(userId);
        requireCanManage(u);
        if (u.getVersion() == null || u.getVersion() != cmd.version()) {
            throw new OptimisticLockingFailureException("Account " + u.getUserCode() + " changed since the form was opened");
        }
        String first = requiredName(cmd.firstName(), "First name");
        String last = requiredName(cmd.lastName(), "Last name");
        String email = email(cmd.email());
        String phone = phone(cmd.phone());

        List<String> fields = new ArrayList<>();
        if (!first.equals(u.getFirstName())) {
            fields.add("firstName");
        }
        if (!last.equals(u.getLastName())) {
            fields.add("lastName");
        }
        if (!Objects.equals(phone, u.getPhone())) {
            fields.add("phone");
        }
        boolean emailChanged = !email.equalsIgnoreCase(u.getEmail());
        if (emailChanged) {
            Optional<PlatformUser> other = userRepository.findByEmailIgnoreCase(email);
            if (other.isPresent() && !other.get().getId().equals(u.getId())) {
                throw new DuplicateResourceException("An account with this e-mail address already exists.");
            }
            fields.add("email");
        }
        if (fields.isEmpty()) {
            return;
        }
        u.setFirstName(first);
        u.setLastName(last);
        u.setPhone(phone);
        u.setEmail(email);
        userRepository.saveAndFlush(u);
        int ended = 0;
        if (emailChanged) {
            // The e-mail is the sign-in name and is bound into every session; sessions under the old one end.
            ended = sessionService.endAllForUser(u.getId(), SessionStatus.REVOKED, SessionService.REASON_ADMIN, actorId(), null);
        }
        auditService.record(AUDIT_ENTITY, u.getId(), AdminAuditService.Action.UPDATE, null,
                AdminAuditService.values("fields", String.join(", ", fields), "emailChanged", emailChanged,
                        "sessionsEnded", emailChanged ? ended : null));
    }

    // ================================================================== status and lock

    @Override
    public int changeAccount(UUID userId, AccountAction action, String reason, Duration lockFor) {
        if (action == null) {
            throw new BusinessException(ApiResponseCode.VALIDATION_ERROR, "Choose an action.");
        }
        PlatformUser u = loadManaged(userId);
        requireCanManage(u);
        Instant now = Instant.now();
        boolean locked = u.getLockedUntil() != null && u.getLockedUntil().isAfter(now);
        AccountAction.Facts facts = new AccountAction.Facts(u.getStatus(), locked);
        if (!action.appliesTo(facts)) {
            throw new InvalidStateTransitionException("PlatformUser", u.getStatus().name() + (locked ? " (locked)" : ""),
                    action.name());
        }
        String why = reason == null ? null : reason.strip();
        if (why != null && why.isEmpty()) {
            why = null;
        }
        if (action.removesAccess() && why == null) {
            throw new BusinessException(ApiResponseCode.VALIDATION_ERROR, "Give a reason.");
        }
        if (why != null && why.length() > MAX_REASON) {
            throw new BusinessException(ApiResponseCode.VALIDATION_ERROR, "The reason must not exceed " + MAX_REASON + " characters.");
        }
        Instant lockedUntil = null;
        if (action == AccountAction.LOCK) {
            if (lockFor == null || lockFor.compareTo(MIN_LOCK) < 0 || lockFor.compareTo(MAX_LOCK) > 0) {
                throw new BusinessException(ApiResponseCode.VALIDATION_ERROR, "Choose how long the account stays locked.");
            }
            lockedUntil = now.plus(lockFor);
        }
        if (action.removesAccess() && isUsableSuperUser(u)) {
            superUserGuard.requireAnotherUsableSuperUser(u.getId());
        }

        UserStatus before = u.getStatus();
        switch (action) {
            case ACTIVATE, DEACTIVATE, SUSPEND -> u.setStatus(action.targetStatus());
            case LOCK -> u.setLockedUntil(lockedUntil);
            case UNLOCK -> {
                u.setLockedUntil(null);
                u.setFailedLoginAttempts(0);
            }
        }
        userRepository.saveAndFlush(u);
        int ended = action.removesAccess()
                ? sessionService.endAllForUser(u.getId(), SessionStatus.REVOKED, SessionService.REASON_ADMIN, actorId(), null)
                : 0;
        eventPublisher.publishEvent(AccessChangedEvent.user(u.getId(), "Account " + action.name().toLowerCase(Locale.ROOT)));
        auditService.record(AUDIT_ENTITY, u.getId(), AdminAuditService.Action.STATUS_CHANGE,
                AdminAuditService.values("status", before, "locked", locked),
                AdminAuditService.values("status", u.getStatus(), "locked", action == AccountAction.LOCK || (locked && action != AccountAction.UNLOCK),
                        "lockedUntil", lockedUntil, "reason", why, "sessionsEnded", ended));
        log.info("Account {} {} by {} ({} session(s) ended)", u.getUserCode(), action, actorId(), ended);
        return ended;
    }

    // ================================================================== roles

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public List<RoleOption> assignableRoles(UUID userId) {
        PlatformUser u = loadManaged(userId);
        if (restriction(u) != null) {
            return List.of();
        }
        return assignable(u).stream().map(PlatformUserManagementServiceImpl::option).toList();
    }

    @Override
    public String assignRole(UUID userId, UUID roleId, String notes) {
        PlatformUser u = loadManaged(userId);
        requireCanManage(u);
        AccessRole role = assignable(u).stream().filter(r -> r.getId().equals(roleId)).findFirst()
                .orElseThrow(() -> new BusinessException(ApiResponseCode.VALIDATION_ERROR,
                        "That role cannot be assigned to this account."));
        String text = notes == null || notes.isBlank() ? null : notes.strip();
        if (text != null && text.length() > MAX_REASON) {
            throw new BusinessException(ApiResponseCode.VALIDATION_ERROR, "Notes must not exceed " + MAX_REASON + " characters.");
        }
        // The access-control service re-checks scope, activity and that the actor holds every permission of the role.
        accessControlService.assignRole(u.getId(), new AssignRoleRequest(role.getId(), null, null, text), null);
        auditService.record(AUDIT_ENTITY, u.getId(), AdminAuditService.Action.UPDATE, null,
                AdminAuditService.values("roleAssigned", role.getCode()));
        return role.getName();
    }

    @Override
    public String revokeRole(UUID userId, UUID assignmentId) {
        PlatformUser u = loadManaged(userId);
        requireCanManage(u);
        UserRoleAssignment a = assignmentRepository.findById(assignmentId)
                .filter(x -> x.getUserId().equals(u.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("UserRoleAssignment", assignmentId));
        AccessRole role = a.getRole();
        if (role.isGlobal()) {
            // Taking a role away needs the same authority as giving it.
            accessControlService.requireActorCanGrantRole(role.getCode());
        }
        // Super-user role: only a super user, never from the last usable one (enforced by the access-control service).
        accessControlService.removeAssignment(u.getId(), a.getId(), null);
        auditService.record(AUDIT_ENTITY, u.getId(), AdminAuditService.Action.UPDATE, null,
                AdminAuditService.values("roleRevoked", role.getCode()));
        return role.getName();
    }

    // ================================================================== sessions

    @Override
    public void revokeSession(UUID userId, UUID sessionId) {
        PlatformUser u = loadManaged(userId);
        requireCanManage(u);
        sessionService.endOwned(u.getId(), sessionId, SessionStatus.REVOKED, SessionService.REASON_ADMIN, actorId());
        auditService.record(AUDIT_ENTITY, u.getId(), AdminAuditService.Action.UPDATE, null,
                AdminAuditService.values("sessionRevoked", true, "sessionsEnded", 1));
    }

    @Override
    public int revokeAllSessions(UUID userId) {
        PlatformUser u = loadManaged(userId);
        requireCanManage(u);
        int ended = sessionService.endAllForUser(u.getId(), SessionStatus.REVOKED, SessionService.REASON_ADMIN, actorId(), null);
        auditService.record(AUDIT_ENTITY, u.getId(), AdminAuditService.Action.UPDATE, null,
                AdminAuditService.values("sessionRevoked", true, "sessionsEnded", ended));
        return ended;
    }

    // ================================================================== target rules

    private PlatformUser loadManaged(UUID userId) {
        if (userId == null) {
            throw new ResourceNotFoundException("PlatformUser", "(none)");
        }
        return userRepository.findById(userId)
                .filter(u -> UserManagementViews.MANAGED_TYPES.contains(u.getPlatformRole()))
                .orElseThrow(() -> new ResourceNotFoundException("PlatformUser", userId));
    }

    /** Throws unless the caller may change this account. */
    private void requireCanManage(PlatformUser target) {
        String restriction = restriction(target);
        if (restriction != null) {
            throw new AccessDeniedException(restriction);
        }
    }

    /**
     * Why the caller may not change this account, or null. Rules: not their own account (no self-service
     * authorization changes here), not a deleted account, and not an account with more authority than the
     * caller could grant: its account type must be one the caller could assign, and a super user can only
     * be changed by a super user.
     */
    private String restriction(PlatformUser target) {
        return grantRules.restriction(target, "You cannot change your own account from User Management.");
    }

    private boolean canGrantAccountType(PlatformRole type) {
        return grantRules.canGrantAccountType(type, actorAccess());
    }

    private boolean isUsableSuperUser(PlatformUser u) {
        return grantRules.isUsableSuperUser(u);
    }

    /**
     * Global roles the caller may assign now: active, compatible with the account's scope, not its account
     * type, not already effectively assigned, and within the caller's own access (super-user roles only by
     * a super user; otherwise the caller must hold every permission of the role).
     */
    private List<AccessRole> assignable(PlatformUser u) {
        return grantRules.assignable(u);
    }

    // ================================================================== helpers

    private static RoleOption option(AccessRole r) {
        return new RoleOption(r.getId(), r.getCode(), r.getName(), r.getScope(), r.isGrantsAllPermissions());
    }

    private static SessionView session(UserSession s, Instant now) {
        return new SessionView(s.getId(), s.getStatus(), s.getStatus() == SessionStatus.ACTIVE && s.isActive(now),
                s.getIpAddress(), s.getDeviceType(), s.getBrowser(), s.getOperatingSystem(), s.getCreatedAt(),
                s.getLastSeenAt(), s.getExpiresAt(), s.getEndedAt(), s.getEndReason());
    }

    private Map<UUID, String> names(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, String> names = new HashMap<>();
        userRepository.findAllById(ids).forEach(p -> names.put(p.getId(), p.getFullName()));
        return names;
    }

    private Map<String, String> auditDetails(AuditLog a) {
        Map<String, String> details = new LinkedHashMap<>();
        addAuditValues(details, a.getOldValue(), "Before: ");
        addAuditValues(details, a.getNewValue(), "");
        return details;
    }

    private void addAuditValues(Map<String, String> into, String json, String prefix) {
        if (json == null || json.isBlank()) {
            return;
        }
        try {
            Map<String, Object> values = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() { });
            values.forEach((k, v) -> {
                if (UserManagementViews.AUDIT_DETAIL_KEYS.contains(k) && v != null) {
                    into.put(prefix + k, String.valueOf(v));
                }
            });
        } catch (Exception unreadable) {
            // Older or foreign rows that are not a JSON object are shown without details.
        }
    }

    private static String requiredName(String value, String label) {
        String v = value == null ? "" : value.strip();
        if (v.isEmpty()) {
            throw new BusinessException(ApiResponseCode.VALIDATION_ERROR, label + " is required.");
        }
        if (v.length() > MAX_NAME || v.chars().anyMatch(Character::isISOControl)) {
            throw new BusinessException(ApiResponseCode.VALIDATION_ERROR, label + " must be at most " + MAX_NAME + " characters.");
        }
        return v;
    }

    static String email(String value) {
        String v = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        if (v.isEmpty() || v.length() > MAX_EMAIL || !EMAIL.matcher(v).matches()) {
            throw new BusinessException(ApiResponseCode.VALIDATION_ERROR, "Enter a valid e-mail address.");
        }
        return v;
    }

    private static String phone(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.strip();
        if (!PHONE.matcher(v).matches()) {
            throw new BusinessException(ApiResponseCode.VALIDATION_ERROR, "Enter a valid phone number.");
        }
        return v;
    }

    private static UUID actorId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof PlatformUserDetails p ? p.getUserId() : null;
    }

    private EffectiveAccess actorAccess() {
        return grantRules.actor();
    }

    private static boolean hasAuthority(String authority) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }
}
