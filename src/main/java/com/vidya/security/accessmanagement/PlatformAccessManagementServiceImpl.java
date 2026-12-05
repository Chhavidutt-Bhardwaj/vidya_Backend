package com.vidya.security.accessmanagement;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vidya.common.api.ApiResponseCode;
import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.master.audit.entity.AuditLog;
import com.vidya.master.audit.repository.AuditLogRepository;
import com.vidya.master.audit.service.AdminAuditService;
import com.vidya.security.access.AccessScope;
import com.vidya.security.access.CriticalPermissions;
import com.vidya.security.access.dto.AssignRoleRequest;
import com.vidya.security.access.dto.PermissionOverrideRequest;
import com.vidya.security.access.dto.PermissionOverrideResponse;
import com.vidya.security.access.dto.PermissionRequest;
import com.vidya.security.access.dto.PermissionResponse;
import com.vidya.security.access.dto.RoleRequest;
import com.vidya.security.access.dto.RoleResponse;
import com.vidya.security.access.dto.UserRoleResponse;
import com.vidya.security.access.entity.AccessPermission;
import com.vidya.security.access.entity.AccessRole;
import com.vidya.security.access.entity.UserPermissionOverride;
import com.vidya.security.access.entity.UserRoleAssignment;
import com.vidya.security.access.repository.AccessPermissionRepository;
import com.vidya.security.access.repository.AccessRoleRepository;
import com.vidya.security.access.repository.UserPermissionOverrideRepository;
import com.vidya.security.access.repository.UserRoleAssignmentRepository;
import com.vidya.security.access.service.AccessControlService;
import com.vidya.security.access.service.AccessGrantRules;
import com.vidya.security.access.service.EffectiveAccess;
import com.vidya.security.access.service.EffectiveAccessService;
import com.vidya.security.access.service.SuperUserGuard;
import com.vidya.security.accessmanagement.AccessManagementViews.Activity;
import com.vidya.security.accessmanagement.AccessManagementViews.AuditEntry;
import com.vidya.security.accessmanagement.AccessManagementViews.Holder;
import com.vidya.security.accessmanagement.AccessManagementViews.OverrideCriteria;
import com.vidya.security.accessmanagement.AccessManagementViews.OverrideView;
import com.vidya.security.accessmanagement.AccessManagementViews.Overview;
import com.vidya.security.accessmanagement.AccessManagementViews.PermissionCriteria;
import com.vidya.security.accessmanagement.AccessManagementViews.PermissionGroup;
import com.vidya.security.accessmanagement.AccessManagementViews.PermissionGroupOption;
import com.vidya.security.accessmanagement.AccessManagementViews.PermissionOption;
import com.vidya.security.accessmanagement.AccessManagementViews.PermissionRow;
import com.vidya.security.accessmanagement.AccessManagementViews.RoleCommand;
import com.vidya.security.accessmanagement.AccessManagementViews.RoleCriteria;
import com.vidya.security.accessmanagement.AccessManagementViews.RoleDetail;
import com.vidya.security.accessmanagement.AccessManagementViews.RoleOption;
import com.vidya.security.accessmanagement.AccessManagementViews.RoleRow;
import com.vidya.security.accessmanagement.AccessManagementViews.UserAccess;
import com.vidya.security.accessmanagement.AccessManagementViews.UserExplanation;
import com.vidya.security.accessmanagement.AccessManagementViews.UserSummary;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.repository.PlatformUserRepository;
import com.vidya.security.usermanagement.PlatformUserDirectory;
import com.vidya.security.usermanagement.UserManagementViews;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(transactionManager = "masterTransactionManager")
public class PlatformAccessManagementServiceImpl implements PlatformAccessManagementService {

    static final String ROLE_ENTITY = "ACCESS_ROLE";
    static final String PERMISSION_ENTITY = "ACCESS_PERMISSION";
    static final String USER_ENTITY = "PLATFORM_USER";
    static final int MAX_TEXT = 500;
    static final int RECENT_ACTIVITY = 15;
    static final int HISTORY = 30;
    static final long MAX_VALIDITY_DAYS = 3650;

    private static final Pattern ROLE_CODE = Pattern.compile("^[A-Z][A-Z0-9_]{1,49}$");
    private static final Pattern CONTROL = Pattern.compile("\\p{Cntrl}");
    private static final Set<String> AUDIT_KEYS = Set.of("code", "name", "description", "scope", "active", "system",
            "permissionsAdded", "permissionsRemoved", "roleAssigned", "roleRevoked", "overrideSet", "overrideRemoved",
            "effect", "validUntil", "reason", "notes", "module", "fields");

    private final AccessControlService accessControlService;
    private final EffectiveAccessService effectiveAccessService;
    private final AccessGrantRules grantRules;
    private final SuperUserGuard superUserGuard;
    private final AdminAuditService auditService;
    private final AccessRoleRepository roleRepository;
    private final AccessPermissionRepository permissionRepository;
    private final UserRoleAssignmentRepository assignmentRepository;
    private final UserPermissionOverrideRepository overrideRepository;
    private final PlatformUserRepository userRepository;
    private final AuditLogRepository auditLogRepository;
    private final PlatformUserDirectory directory;
    private final ObjectMapper objectMapper;

    // ================================================================== overview

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public Overview overview() {
        long grants = 0;
        long denies = 0;
        for (Object[] row : overrideRepository.countByEffect(UserManagementViews.MANAGED_TYPES)) {
            long n = ((Number) row[1]).longValue();
            if (row[0] == UserPermissionOverride.Effect.DENY) {
                denies = n;
            } else {
                grants = n;
            }
        }
        return new Overview(roleRepository.countGlobal(), roleRepository.countGlobalActive(), permissionRepository.count(),
                permissionRepository.countByActiveTrue(),
                assignmentRepository.countUsersWithAssignments(UserManagementViews.MANAGED_TYPES),
                grants + denies, grants, denies, activity(auditLogRepository.findRecentAccessActivity(RECENT_ACTIVITY)));
    }

    private List<Activity> activity(List<AuditLog> rows) {
        Set<UUID> roleIds = new HashSet<>();
        Set<UUID> permissionIds = new HashSet<>();
        Set<UUID> people = new HashSet<>();
        for (AuditLog a : rows) {
            switch (a.getEntityType()) {
                case ROLE_ENTITY -> roleIds.add(a.getEntityId());
                case PERMISSION_ENTITY -> permissionIds.add(a.getEntityId());
                default -> people.add(a.getEntityId());
            }
            if (a.getPerformedBy() != null) {
                people.add(a.getPerformedBy());
            }
        }
        Map<UUID, AccessRole> roles = roleIds.isEmpty() ? Map.of()
                : roleRepository.findAllById(roleIds).stream().collect(Collectors.toMap(AccessRole::getId, Function.identity()));
        Map<UUID, AccessPermission> permissions = permissionIds.isEmpty() ? Map.of()
                : permissionRepository.findAllById(permissionIds).stream().collect(Collectors.toMap(AccessPermission::getId, Function.identity()));
        Map<UUID, PlatformUser> users = people.isEmpty() ? Map.of()
                : userRepository.findAllById(people).stream().collect(Collectors.toMap(PlatformUser::getId, Function.identity()));
        List<Activity> result = new ArrayList<>();
        for (AuditLog a : rows) {
            Map<String, String> details = details(a);
            String subject;
            String roleCode = null;
            String userCode = null;
            String kind;
            switch (a.getEntityType()) {
                case ROLE_ENTITY -> {
                    kind = "ROLE";
                    AccessRole r = roles.get(a.getEntityId());
                    roleCode = r != null && r.isGlobal() ? r.getCode() : null;
                    subject = r != null ? r.getName() : details.getOrDefault("code", "Deleted role");
                }
                case PERMISSION_ENTITY -> {
                    kind = "PERMISSION";
                    AccessPermission p = permissions.get(a.getEntityId());
                    subject = p != null ? p.getCode() : details.getOrDefault("code", "Permission");
                }
                default -> {
                    kind = "USER";
                    PlatformUser u = users.get(a.getEntityId());
                    subject = u != null ? u.getFullName() : "Account";
                    userCode = u != null && UserManagementViews.MANAGED_TYPES.contains(u.getPlatformRole()) ? u.getUserCode() : null;
                }
            }
            result.add(new Activity(kind, subject, roleCode, userCode, a.getAction(), name(a.getPerformedBy() == null ? null : users.get(a.getPerformedBy())),
                    a.getCreatedAt(), details));
        }
        return result;
    }

    // ================================================================== roles (read)

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public Page<RoleRow> roles(RoleCriteria c, Pageable pageable) {
        Collection<AccessScope> scopes = c.scope() == null ? EnumSet.allOf(AccessScope.class) : List.of(c.scope());
        Collection<Boolean> active = c.active() == null ? List.of(true, false) : List.of(c.active());
        Page<AccessRole> page = roleRepository.searchGlobal(scopes, active, lower(c.search()), pageable);
        List<UUID> ids = page.getContent().stream().map(AccessRole::getId).toList();
        Map<UUID, Long> permissionCounts = ids.isEmpty() ? Map.of() : counts(roleRepository.countPermissionsByRoleIds(ids));
        Map<UUID, Long> assignmentCounts = ids.isEmpty() ? Map.of() : counts(assignmentRepository.countActiveByRoleIds(ids));
        Map<String, Long> typeCounts = ids.isEmpty() ? Map.of() : accountTypeCounts();
        return page.map(r -> new RoleRow(r.getId(), r.getCode(), r.getName(), r.getDescription(), r.getScope(), r.isActive(),
                r.isSystem(), r.isGrantsAllPermissions(), permissionCounts.getOrDefault(r.getId(), 0L),
                assignmentCounts.getOrDefault(r.getId(), 0L) + typeCounts.getOrDefault(r.getCode(), 0L)));
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public Optional<RoleDetail> role(String code) {
        if (code == null || !ROLE_CODE.matcher(code).matches()) {
            return Optional.empty();
        }
        return roleRepository.findGlobalWithPermissionsByCode(code).map(this::detail);
    }

    private RoleDetail detail(AccessRole r) {
        EffectiveAccess actor = grantRules.actor();
        Set<String> held = r.getPermissions().stream().map(AccessPermission::getCode).collect(Collectors.toSet());
        String restriction = roleRestriction(r, actor);
        List<PermissionGroup> addable = List.of();
        if (restriction == null && !r.isGrantsAllPermissions()) {
            addable = groups(permissionRepository.findByActiveTrue().stream()
                    .filter(p -> !held.contains(p.getCode()))
                    .filter(p -> fitsRole(r, p))
                    .filter(p -> actor.superUser() || actor.hasPermission(p.getCode()))
                    .toList(), Map.of());
        }
        Set<String> protectedCodes = r.isSystem() && !actor.superUser()
                ? held.stream().filter(CriticalPermissions::isCritical).collect(Collectors.toCollection(TreeSet::new)) : Set.of();
        Map<UUID, Long> roleCounts = r.getPermissions().isEmpty() ? Map.of()
                : counts(roleRepository.countRolesByPermissionIds(r.getPermissions().stream().map(AccessPermission::getId).toList()));
        long holders = counts(assignmentRepository.countActiveByRoleIds(List.of(r.getId()))).getOrDefault(r.getId(), 0L)
                + accountTypeCounts().getOrDefault(r.getCode(), 0L);
        List<AuditLog> rows = auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(ROLE_ENTITY, r.getId(),
                PageRequest.of(0, HISTORY)).getContent();
        Set<UUID> people = new HashSet<>();
        rows.stream().map(AuditLog::getPerformedBy).filter(Objects::nonNull).forEach(people::add);
        if (r.getUpdatedBy() != null) {
            people.add(r.getUpdatedBy());
        }
        Map<UUID, String> names = names(people);
        boolean manageable = restriction == null;
        return new RoleDetail(r.getId(), r.getCode(), r.getName(), r.getDescription(), r.getScope(), r.isActive(), r.isSystem(),
                r.isGrantsAllPermissions(), r.getVersion() == null ? 0 : r.getVersion(), r.getCreatedAt(), r.getUpdatedAt(),
                r.getUpdatedBy() == null ? null : names.get(r.getUpdatedBy()), groups(new ArrayList<>(r.getPermissions()), roleCounts), held.size(), holders,
                r.getScope().isSchoolBound(), restriction, manageable && !r.isSystem(),
                manageable && r.isActive() && !r.isGrantsAllPermissions() && (!r.isSystem() || actor.superUser()),
                addable, protectedCodes, history(rows, names));
    }

    /** Why the caller may not change this role, or null. */
    private String roleRestriction(AccessRole r, EffectiveAccess actor) {
        if (!hasAuthority("ACCESS_CONTROL_MANAGE")) {
            return "You can view roles but not change them.";
        }
        if (r.isGrantsAllPermissions()) {
            return "The super-user role always holds every permission. It cannot be changed here.";
        }
        return null;
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public Page<Holder> roleHolders(UUID roleId, Pageable pageable) {
        AccessRole r = roleRepository.findById(roleId).filter(AccessRole::isGlobal)
                .orElseThrow(() -> new ResourceNotFoundException("Role", roleId));
        return userRepository.findRoleHolders(UserManagementViews.MANAGED_TYPES, r.getId(), r.getCode(), pageable)
                .map(u -> new Holder(u.getUserCode(), u.getFullName(), u.getEmail(), u.getPlatformRole(), u.getStatus(),
                        u.getPlatformRole().name().equals(r.getCode())));
    }

    // ================================================================== permissions (read)

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public Page<PermissionRow> permissions(PermissionCriteria c, Pageable pageable) {
        Collection<AccessPermission.PermissionScope> scopes = c.scope() == null
                ? EnumSet.allOf(AccessPermission.PermissionScope.class) : List.of(c.scope());
        String module = c.module() == null || c.module().isBlank() ? null : c.module().strip().toUpperCase(Locale.ROOT);
        Page<AccessPermission> page = permissionRepository.search(scopes, module, lower(c.search()), pageable);
        List<UUID> ids = page.getContent().stream().map(AccessPermission::getId).toList();
        Map<UUID, Long> roleCounts = ids.isEmpty() ? Map.of() : counts(roleRepository.countRolesByPermissionIds(ids));
        return page.map(p -> row(p, roleCounts));
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public List<String> permissionModules() {
        return permissionRepository.findModuleCodes();
    }

    // ================================================================== users (read)

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public Page<UserManagementViews.UserRow> users(UserManagementViews.SearchCriteria criteria, Pageable pageable) {
        return directory.search(criteria, pageable);
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public Optional<UserAccess> user(String userCode) {
        return findManaged(userCode).map(this::userAccess);
    }

    private UserAccess userAccess(PlatformUser u) {
        String restriction = hasAuthority("ACCESS_CONTROL_MANAGE")
                ? grantRules.restriction(u, "You cannot change your own access.")
                : "You can view this account's access but not change it.";
        List<UserRoleResponse> roles = accessControlService.listUserRoles(u.getId(), null);
        List<UserPermissionOverride> overrides = overrideRepository.findByUserIdWithPermission(u.getId());
        // Only access changes: sign-ins and account changes share the PLATFORM_USER audit type.
        List<AuditLog> rows = auditLogRepository.findUserAccessHistory(u.getId(), HISTORY);
        Set<UUID> people = new HashSet<>();
        roles.stream().map(UserRoleResponse::assignedBy).filter(Objects::nonNull).forEach(people::add);
        overrides.stream().map(UserPermissionOverride::getCreatedBy).filter(Objects::nonNull).forEach(people::add);
        rows.stream().map(AuditLog::getPerformedBy).filter(Objects::nonNull).forEach(people::add);
        Map<UUID, String> names = names(people);
        Instant now = Instant.now();
        List<OverrideView> overrideViews = overrides.stream()
                .sorted(Comparator.comparing((UserPermissionOverride o) -> o.getPermission().getCode()))
                .map(o -> overrideView(o, u, names, now)).toList();
        List<RoleOption> assignable = List.of();
        List<PermissionGroupOption> overridable = List.of();
        if (restriction == null) {
            assignable = grantRules.assignable(u).stream()
                    .map(r -> new RoleOption(r.getId(), r.getCode(), r.getName(), r.getScope(), r.isGrantsAllPermissions())).toList();
            AccessScope scope = u.getPlatformRole().getScope();
            Map<String, List<PermissionOption>> byModule = new TreeMap<>();
            permissionRepository.findByActiveTrue().stream()
                    .filter(p -> scope != AccessScope.COMMUNITY || p.getScope() != AccessPermission.PermissionScope.PLATFORM)
                    .sorted(Comparator.comparing(AccessPermission::getCode))
                    .forEach(p -> byModule.computeIfAbsent(p.getModuleCode(), k -> new ArrayList<>())
                            .add(new PermissionOption(p.getId(), p.getCode(), p.getName(), p.getModuleCode())));
            overridable = byModule.entrySet().stream().map(e -> new PermissionGroupOption(e.getKey(), List.copyOf(e.getValue()))).toList();
        }
        Map<UUID, String> assignedBy = new HashMap<>();
        roles.stream().map(UserRoleResponse::assignedBy).filter(Objects::nonNull)
                .forEach(id -> assignedBy.put(id, names.getOrDefault(id, "Unknown user")));
        return new UserAccess(summary(u), restriction, roles, assignedBy, overrideViews, assignable, overridable, history(rows, names));
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public Optional<UserExplanation> explain(String userCode) {
        return findManaged(userCode).map(u -> new UserExplanation(summary(u), effectiveAccessService.explain(u)));
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public Page<OverrideView> overrides(OverrideCriteria c, Pageable pageable) {
        Collection<UserPermissionOverride.Effect> effects = c.effect() == null
                ? EnumSet.allOf(UserPermissionOverride.Effect.class) : List.of(c.effect());
        Page<UserPermissionOverride> page = overrideRepository.search(UserManagementViews.MANAGED_TYPES, effects, lower(c.search()), pageable);
        Set<UUID> people = new HashSet<>();
        page.getContent().forEach(o -> {
            people.add(o.getUserId());
            if (o.getCreatedBy() != null) {
                people.add(o.getCreatedBy());
            }
        });
        Map<UUID, PlatformUser> users = people.isEmpty() ? Map.of()
                : userRepository.findAllById(people).stream().collect(Collectors.toMap(PlatformUser::getId, Function.identity()));
        Map<UUID, String> names = new HashMap<>();
        users.forEach((id, p) -> names.put(id, p.getFullName()));
        Instant now = Instant.now();
        return page.map(o -> overrideView(o, users.get(o.getUserId()), names, now));
    }

    // ================================================================== roles (manage, pages)

    @Override
    public String createRole(RoleCommand cmd) {
        String code = cmd.code() == null ? "" : cmd.code().strip().toUpperCase(Locale.ROOT);
        if (!ROLE_CODE.matcher(code).matches()) {
            throw invalid("Role code: 2 to 50 capital letters, digits or underscores, starting with a letter.");
        }
        if (cmd.scope() == null || !AccessManagementViews.CREATABLE_ROLE_SCOPES.contains(cmd.scope())) {
            throw invalid("Choose a platform or community scope.");
        }
        if (Set.of(PlatformRole.values()).stream().anyMatch(t -> t.name().equals(code))) {
            throw invalid("That code is reserved for an account type.");
        }
        RoleResponse created = accessControlService.createRole(new RoleRequest(code, text(cmd.name(), "Name", 100, true),
                text(cmd.description(), "Description", MAX_TEXT, false), cmd.scope(), true, null), null);
        auditService.record(ROLE_ENTITY, created.id(), AdminAuditService.Action.CREATE, null,
                AdminAuditService.values("code", created.code(), "name", created.name(), "scope", created.scope(), "active", true));
        return created.code();
    }

    @Override
    public void renameRole(UUID roleId, String name, String description, long version) {
        AccessRole r = loadGlobalRole(roleId);
        requireVersion(r, version);
        requireNotSuperUserRole(r);
        String n = text(name, "Name", 100, true);
        String d = text(description, "Description", MAX_TEXT, false);
        Map<String, Object> before = AdminAuditService.values("name", r.getName(), "description", r.getDescription());
        accessControlService.updateRole(r.getId(), new RoleRequest(null, n, d, null, null, null), null);
        auditService.record(ROLE_ENTITY, r.getId(), AdminAuditService.Action.UPDATE, before,
                AdminAuditService.values("code", r.getCode(), "name", n, "description", d));
    }

    @Override
    public void setRoleActive(UUID roleId, boolean active, long version) {
        AccessRole r = loadGlobalRole(roleId);
        requireVersion(r, version);
        requireNotSuperUserRole(r);
        if (r.isActive() == active) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR,
                    "The role is already " + (active ? "active" : "inactive") + ".");
        }
        requireRoleChangeAllowed(r, active, null);
        accessControlService.updateRole(r.getId(), new RoleRequest(null, r.getName(), r.getDescription(), null, active, null), null);
        auditService.record(ROLE_ENTITY, r.getId(), AdminAuditService.Action.STATUS_CHANGE,
                AdminAuditService.values("active", !active), AdminAuditService.values("code", r.getCode(), "active", active));
    }

    @Override
    public int addRolePermissions(UUID roleId, Set<UUID> permissionIds) {
        AccessRole r = loadGlobalRole(roleId);
        requireNotSuperUserRole(r);
        if (permissionIds == null || permissionIds.isEmpty()) {
            throw invalid("Choose at least one permission.");
        }
        List<AccessPermission> found = permissionRepository.findAllById(permissionIds);
        if (found.size() != permissionIds.size() || found.stream().anyMatch(p -> !p.isActive())) {
            throw invalid("One of the chosen permissions does not exist or is inactive.");
        }
        Set<String> codes = found.stream().map(AccessPermission::getCode).collect(Collectors.toCollection(TreeSet::new));
        Set<String> current = codes(r);
        codes.removeAll(current);
        if (codes.isEmpty()) {
            throw invalid("The role already has these permissions.");
        }
        // AccessControlService checks that each permission fits the role's scope and that the caller holds it.
        accessControlService.addRolePermissions(r.getId(), codes, null);
        auditService.record(ROLE_ENTITY, r.getId(), AdminAuditService.Action.UPDATE, null,
                AdminAuditService.values("code", r.getCode(), "permissionsAdded", String.join(", ", codes)));
        return codes.size();
    }

    @Override
    public String removeRolePermission(UUID roleId, UUID permissionId) {
        AccessRole r = loadGlobalRole(roleId);
        requireNotSuperUserRole(r);
        AccessPermission p = permissionRepository.findById(permissionId)
                .filter(x -> codes(r).contains(x.getCode()))
                .orElseThrow(() -> new ResourceNotFoundException("Permission", permissionId));
        removePermissionCore(r, p.getCode());
        return p.getCode();
    }

    @Override
    public void deleteRole(UUID roleId) {
        AccessRole r = loadGlobalRole(roleId);
        deleteRoleCore(r);
    }

    // ================================================================== users (manage, pages)

    @Override
    public String assignRole(UUID userId, UUID roleId, Instant validUntil, String notes) {
        PlatformUser u = loadManaged(userId);
        requireNoRestriction(u);
        AccessRole role = grantRules.assignable(u).stream().filter(r -> r.getId().equals(roleId)).findFirst()
                .orElseThrow(() -> invalid("That role cannot be assigned to this account."));
        Instant until = validity(validUntil);
        String text = text(notes, "Notes", MAX_TEXT, false);
        // The access-control service re-checks scope, activity and that the caller holds every permission of the role.
        accessControlService.assignRole(u.getId(), new AssignRoleRequest(role.getId(), null, until, text), null);
        auditService.record(USER_ENTITY, u.getId(), AdminAuditService.Action.UPDATE, null,
                AdminAuditService.values("roleAssigned", role.getCode(), "validUntil", until, "notes", text));
        return role.getName();
    }

    @Override
    public String revokeRole(UUID userId, UUID assignmentId) {
        PlatformUser u = loadManaged(userId);
        requireNoRestriction(u);
        return removeAssignmentCore(u, assignmentId);
    }

    @Override
    public String setOverride(UUID userId, UUID permissionId, UserPermissionOverride.Effect effect, String reason, Instant validUntil) {
        PlatformUser u = loadManaged(userId);
        requireNoRestriction(u);
        AccessPermission p = permissionRepository.findById(permissionId).filter(AccessPermission::isActive)
                .orElseThrow(() -> invalid("Choose an active permission."));
        setOverrideCore(u, p, effect, reason, validUntil);
        return p.getCode();
    }

    @Override
    public String removeOverride(UUID userId, UUID overrideId) {
        PlatformUser u = loadManaged(userId);
        requireNoRestriction(u);
        return removeOverrideCore(u, overrideId);
    }

    // ================================================================== REST API

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public List<PermissionResponse> apiListPermissions() {
        return accessControlService.listPermissions();
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public List<RoleResponse> apiListRoles(boolean includePermissions) {
        return accessControlService.listRoles(null, includePermissions);
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public RoleResponse apiGetRole(UUID roleId) {
        return accessControlService.getRole(roleId, null);
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public List<UserRoleResponse> apiListUserRoles(UUID userId) {
        return accessControlService.listUserRoles(userId, null);
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public List<PermissionOverrideResponse> apiListOverrides(UUID userId) {
        return accessControlService.listOverrides(userId);
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public com.vidya.security.access.dto.EffectiveAccessResponse apiEffectiveAccess(UUID userId) {
        return accessControlService.effectiveAccess(userId, null);
    }

    @Override
    public void apiEvictCache() {
        accessControlService.evictCache();
    }

    @Override
    public PermissionResponse apiCreatePermission(PermissionRequest request) {
        requireSuperUser("Only a super user can define permissions.");
        PermissionResponse created = accessControlService.createPermission(request);
        auditService.record(PERMISSION_ENTITY, created.id(), AdminAuditService.Action.CREATE, null,
                AdminAuditService.values("code", created.code(), "name", created.name(), "scope", created.scope(),
                        "module", created.moduleCode()));
        return created;
    }

    @Override
    public PermissionResponse apiUpdatePermission(UUID permissionId, PermissionRequest request) {
        requireSuperUser("Only a super user can change permission definitions.");
        AccessPermission p = permissionRepository.findById(permissionId)
                .orElseThrow(() -> new ResourceNotFoundException("Permission", permissionId));
        if (CriticalPermissions.isCritical(p.getCode())) {
            if (Boolean.FALSE.equals(request.active())) {
                throw invalid("Critical permission " + p.getCode() + " cannot be deactivated: nobody could administer access without it.");
            }
            if (request.scope() != null && request.scope() != p.getScope()) {
                throw invalid("The scope of critical permission " + p.getCode() + " cannot be changed.");
            }
        }
        Map<String, Object> before = AdminAuditService.values("name", p.getName(), "scope", p.getScope(), "active", p.isActive(),
                "module", p.getModuleCode());
        PermissionResponse updated = accessControlService.updatePermission(permissionId, request);
        auditService.record(PERMISSION_ENTITY, permissionId, AdminAuditService.Action.UPDATE, before,
                AdminAuditService.values("code", updated.code(), "name", updated.name(), "scope", updated.scope(),
                        "active", updated.active(), "module", updated.moduleCode()));
        return updated;
    }

    @Override
    public RoleResponse apiCreateRole(RoleRequest request) {
        RoleResponse created = accessControlService.createRole(request, null);
        auditService.record(ROLE_ENTITY, created.id(), AdminAuditService.Action.CREATE, null,
                AdminAuditService.values("code", created.code(), "name", created.name(), "scope", created.scope(),
                        "active", created.active(), "permissionsAdded", join(created.permissionCodes())));
        return created;
    }

    @Override
    public RoleResponse apiUpdateRole(UUID roleId, RoleRequest request) {
        AccessRole r = loadRole(roleId);
        requireRoleChangeAllowed(r, request.active(), request.permissionCodes() == null ? null : trimmed(request.permissionCodes()));
        Set<String> before = codes(r);
        Map<String, Object> old = AdminAuditService.values("name", r.getName(), "description", r.getDescription(), "active", r.isActive());
        RoleResponse updated = accessControlService.updateRole(roleId, request, null);
        auditService.record(ROLE_ENTITY, roleId, AdminAuditService.Action.UPDATE, old, roleChange(updated, before));
        return updated;
    }

    @Override
    public RoleResponse apiReplaceRolePermissions(UUID roleId, Set<String> codes) {
        AccessRole r = loadRole(roleId);
        requireRoleChangeAllowed(r, null, trimmed(codes));
        Set<String> before = codes(r);
        RoleResponse updated = accessControlService.replaceRolePermissions(roleId, codes, null);
        auditService.record(ROLE_ENTITY, roleId, AdminAuditService.Action.UPDATE, null, roleChange(updated, before));
        return updated;
    }

    @Override
    public RoleResponse apiAddRolePermissions(UUID roleId, Set<String> codes) {
        AccessRole r = loadRole(roleId);
        Set<String> before = codes(r);
        RoleResponse updated = accessControlService.addRolePermissions(roleId, codes, null);
        auditService.record(ROLE_ENTITY, roleId, AdminAuditService.Action.UPDATE, null, roleChange(updated, before));
        return updated;
    }

    @Override
    public RoleResponse apiRemoveRolePermission(UUID roleId, String code) {
        AccessRole r = loadRole(roleId);
        return removePermissionCore(r, code == null ? "" : code.strip());
    }

    @Override
    public void apiDeleteRole(UUID roleId) {
        deleteRoleCore(loadRole(roleId));
    }

    @Override
    public UserRoleResponse apiAssignRole(UUID userId, AssignRoleRequest request) {
        PlatformUser u = loadUser(userId);
        requireMayChangeAccess(u);
        UserRoleResponse assigned = accessControlService.assignRole(userId, request, null);
        auditService.record(USER_ENTITY, userId, AdminAuditService.Action.UPDATE, null,
                AdminAuditService.values("roleAssigned", assigned.roleCode(), "validUntil", assigned.validUntil(),
                        "notes", assigned.notes()));
        return assigned;
    }

    @Override
    public void apiRemoveAssignment(UUID userId, UUID assignmentId) {
        PlatformUser u = loadUser(userId);
        requireMayChangeAccess(u);
        removeAssignmentCore(u, assignmentId);
    }

    @Override
    public PermissionOverrideResponse apiUpsertOverride(UUID userId, PermissionOverrideRequest request) {
        PlatformUser u = loadUser(userId);
        requireMayChangeAccess(u);
        String code = request.permissionCode() == null ? "" : request.permissionCode().strip();
        AccessPermission p = permissionRepository.findByCode(code)
                .orElseThrow(() -> new ResourceNotFoundException("Permission", code));
        return setOverrideCore(u, p, request.effect(), request.reason(), request.validUntil());
    }

    @Override
    public void apiDeleteOverride(UUID userId, UUID overrideId) {
        PlatformUser u = loadUser(userId);
        requireMayChangeAccess(u);
        removeOverrideCore(u, overrideId);
    }

    // ================================================================== shared change rules

    private RoleResponse removePermissionCore(AccessRole r, String code) {
        Set<String> current = codes(r);
        if (!current.contains(code)) {
            throw new ResourceNotFoundException("Permission", code);
        }
        Set<String> after = new HashSet<>(current);
        after.remove(code);
        requireRoleChangeAllowed(r, null, after);
        RoleResponse updated = accessControlService.removeRolePermission(r.getId(), code, null);
        auditService.record(ROLE_ENTITY, r.getId(), AdminAuditService.Action.UPDATE, null,
                AdminAuditService.values("code", r.getCode(), "permissionsRemoved", code));
        return updated;
    }

    private void deleteRoleCore(AccessRole r) {
        Map<String, Object> before = AdminAuditService.values("code", r.getCode(), "name", r.getName(), "scope", r.getScope(),
                "permissionsRemoved", join(codes(r)));
        accessControlService.deleteRole(r.getId(), null); // system roles are refused there
        auditService.record(ROLE_ENTITY, r.getId(), AdminAuditService.Action.DELETE, before, null);
    }

    private String removeAssignmentCore(PlatformUser u, UUID assignmentId) {
        UserRoleAssignment a = assignmentRepository.findById(assignmentId)
                .filter(x -> x.getUserId().equals(u.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("UserRoleAssignment", assignmentId));
        AccessRole role = a.getRole();
        if (role.isGlobal() && !AccessGrantRules.canGrant(role, grantRules.actor())) {
            throw new AccessDeniedException("Taking a role away needs the same authority as giving it: you cannot grant "
                    + role.getName() + ".");
        }
        // Super-user role: only a super user, never from the last usable one (enforced by the access-control service).
        accessControlService.removeAssignment(u.getId(), a.getId(), null);
        auditService.record(USER_ENTITY, u.getId(), AdminAuditService.Action.UPDATE, null,
                AdminAuditService.values("roleRevoked", role.getCode()));
        return role.getName();
    }

    private PermissionOverrideResponse setOverrideCore(PlatformUser u, AccessPermission p, UserPermissionOverride.Effect effect,
                                                       String reason, Instant validUntil) {
        if (effect == null) {
            throw invalid("Choose GRANT or DENY.");
        }
        String why = text(reason, "Reason", MAX_TEXT, true);
        Instant until = validity(validUntil);
        EffectiveAccess actor = grantRules.actor();
        if (effect == UserPermissionOverride.Effect.GRANT) {
            if (u.getPlatformRole().getScope() == AccessScope.COMMUNITY && p.getScope() == AccessPermission.PermissionScope.PLATFORM) {
                throw invalid("Platform permissions cannot be granted to community accounts.");
            }
            if (!actor.superUser() && !actor.hasPermission(p.getCode())) {
                throw new AccessDeniedException("You cannot grant a permission you do not hold: " + p.getCode());
            }
        } else if (CriticalPermissions.isCritical(p.getCode()) && grantRules.isUsableSuperUser(u)) {
            superUserGuard.requireAnotherUsableSuperUser(u.getId());
        }
        Optional<UserPermissionOverride> existing = overrideRepository.findByUserIdAndPermissionId(u.getId(), p.getId());
        Map<String, Object> before = existing.map(o -> AdminAuditService.values("overrideSet", p.getCode(),
                "effect", o.getEffect(), "validUntil", o.getValidUntil())).orElse(null);
        PermissionOverrideResponse saved = accessControlService.upsertOverride(u.getId(),
                new PermissionOverrideRequest(p.getCode(), effect, why, until));
        auditService.record(USER_ENTITY, u.getId(), AdminAuditService.Action.UPDATE, before,
                AdminAuditService.values("overrideSet", p.getCode(), "effect", effect, "validUntil", until, "reason", why));
        return saved;
    }

    private String removeOverrideCore(PlatformUser u, UUID overrideId) {
        UserPermissionOverride o = overrideRepository.findByUserIdWithPermission(u.getId()).stream()
                .filter(x -> x.getId().equals(overrideId)).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("UserPermissionOverride", overrideId));
        String code = o.getPermission().getCode();
        EffectiveAccess actor = grantRules.actor();
        if (o.getEffect() == UserPermissionOverride.Effect.DENY && !actor.superUser() && !actor.hasPermission(code)) {
            throw new AccessDeniedException("Lifting a denial gives the permission back: you can only do that for a permission you hold ("
                    + code + ").");
        }
        accessControlService.deleteOverride(u.getId(), o.getId());
        auditService.record(USER_ENTITY, u.getId(), AdminAuditService.Action.UPDATE,
                AdminAuditService.values("overrideSet", code, "effect", o.getEffect()),
                AdminAuditService.values("overrideRemoved", code, "effect", o.getEffect()));
        return code;
    }

    /**
     * System roles keep their critical permissions and stay active unless a super user changes them.
     * {@code newActive}/{@code newCodes} are the requested values (null = unchanged).
     */
    private void requireRoleChangeAllowed(AccessRole r, Boolean newActive, Set<String> newCodes) {
        if (!r.isSystem() || grantRules.actor().superUser()) {
            return;
        }
        if (Boolean.FALSE.equals(newActive) && r.isActive()) {
            throw new AccessDeniedException("Only a super user can deactivate the system role " + r.getCode() + ".");
        }
        if (newCodes != null) {
            Set<String> lost = codes(r).stream().filter(CriticalPermissions::isCritical).filter(c -> !newCodes.contains(c))
                    .collect(Collectors.toCollection(TreeSet::new));
            if (!lost.isEmpty()) {
                throw new AccessDeniedException("Only a super user can remove critical permissions " + lost
                        + " from the system role " + r.getCode() + ".");
            }
        }
    }

    /**
     * Platform-wide rule for any account (REST API): nobody changes their own access, a deleted account is
     * left alone, and only a super user changes a super user's access.
     */
    private void requireMayChangeAccess(PlatformUser target) {
        if (target.getId().equals(AccessGrantRules.actorId())) {
            throw new AccessDeniedException("You cannot change your own access.");
        }
        if (target.getStatus() == UserStatus.DELETED) {
            throw invalid("Deleted accounts cannot be changed.");
        }
        if (!grantRules.actor().superUser() && effectiveAccessService.resolveFresh(target).superUser()) {
            throw new AccessDeniedException("Only a super user can change a super user's access.");
        }
    }

    /** The pages' rule for platform and community accounts (same as User Management). */
    private void requireNoRestriction(PlatformUser u) {
        String restriction = grantRules.restriction(u, "You cannot change your own access.");
        if (restriction != null) {
            throw new AccessDeniedException(restriction);
        }
    }

    private void requireSuperUser(String message) {
        if (!grantRules.actor().superUser()) {
            throw new AccessDeniedException(message);
        }
    }

    private static void requireNotSuperUserRole(AccessRole r) {
        if (r.isGrantsAllPermissions()) {
            throw new AccessDeniedException("The super-user role always holds every permission. It cannot be changed here.");
        }
    }

    private static void requireVersion(AccessRole r, long version) {
        if (r.getVersion() == null || r.getVersion() != version) {
            throw new OptimisticLockingFailureException("Role " + r.getCode() + " changed since the page was opened");
        }
    }

    // ================================================================== loading

    private AccessRole loadRole(UUID roleId) {
        if (roleId == null) {
            throw new ResourceNotFoundException("Role", "(none)");
        }
        return roleRepository.findWithPermissionsById(roleId).orElseThrow(() -> new ResourceNotFoundException("Role", roleId));
    }

    private AccessRole loadGlobalRole(UUID roleId) {
        AccessRole r = loadRole(roleId);
        if (!r.isGlobal()) {
            throw new ResourceNotFoundException("Role", roleId);
        }
        return r;
    }

    private PlatformUser loadUser(UUID userId) {
        if (userId == null) {
            throw new ResourceNotFoundException("PlatformUser", "(none)");
        }
        return userRepository.findById(userId).orElseThrow(() -> new ResourceNotFoundException("PlatformUser", userId));
    }

    private PlatformUser loadManaged(UUID userId) {
        PlatformUser u = loadUser(userId);
        if (!UserManagementViews.MANAGED_TYPES.contains(u.getPlatformRole())) {
            throw new ResourceNotFoundException("PlatformUser", userId);
        }
        return u;
    }

    private Optional<PlatformUser> findManaged(String userCode) {
        if (userCode == null || userCode.isBlank()) {
            return Optional.empty();
        }
        return userRepository.findByUserCode(userCode.strip())
                .filter(u -> UserManagementViews.MANAGED_TYPES.contains(u.getPlatformRole()));
    }

    // ================================================================== mapping helpers

    private static UserSummary summary(PlatformUser u) {
        return new UserSummary(u.getId(), u.getUserCode(), u.getFullName(), u.getEmail(), u.getPlatformRole(),
                u.getPlatformRole().getScope(), u.getStatus(), u.isAccountLocked() && u.getLockedUntil() != null);
    }

    private static OverrideView overrideView(UserPermissionOverride o, PlatformUser u, Map<UUID, String> names, Instant now) {
        return new OverrideView(o.getId(), u == null ? null : u.getUserCode(), u == null ? "Unknown account" : u.getFullName(),
                o.getPermission().getCode(), o.getPermission().getName(), o.getEffect(), o.getReason(),
                o.getCreatedBy() == null ? null : names.getOrDefault(o.getCreatedBy(), "Unknown user"),
                o.getCreatedAt(), o.getValidUntil(), o.isEffective(now));
    }

    private static PermissionRow row(AccessPermission p, Map<UUID, Long> roleCounts) {
        return new PermissionRow(p.getId(), p.getCode(), p.getName(), p.getDescription(), p.getModuleCode(), p.getScope(),
                p.isActive(), p.getFeatureCode(), roleCounts.getOrDefault(p.getId(), 0L), CriticalPermissions.isCritical(p.getCode()));
    }

    private static List<PermissionGroup> groups(List<AccessPermission> permissions, Map<UUID, Long> roleCounts) {
        Map<String, List<PermissionRow>> byModule = new TreeMap<>();
        permissions.stream().sorted(Comparator.comparing(AccessPermission::getCode))
                .forEach(p -> byModule.computeIfAbsent(p.getModuleCode(), k -> new ArrayList<>()).add(row(p, roleCounts)));
        return byModule.entrySet().stream().map(e -> new PermissionGroup(e.getKey(), List.copyOf(e.getValue()))).toList();
    }

    /** Display filter only: the same scope rule AccessControlService enforces when the permission is added. */
    private static boolean fitsRole(AccessRole role, AccessPermission p) {
        return switch (role.getScope()) {
            case PLATFORM -> true;
            case COMMUNITY -> p.getScope() != AccessPermission.PermissionScope.PLATFORM;
            case SCHOOL, SCHOOL_PORTAL -> p.getScope() == AccessPermission.PermissionScope.SCHOOL;
        };
    }

    private Map<String, Long> accountTypeCounts() {
        Map<String, Long> result = new HashMap<>();
        for (Object[] row : userRepository.countByAccountType()) {
            result.put(((PlatformRole) row[0]).name(), ((Number) row[1]).longValue());
        }
        return result;
    }

    private static Map<UUID, Long> counts(List<Object[]> rows) {
        Map<UUID, Long> result = new HashMap<>();
        for (Object[] row : rows) {
            result.put((UUID) row[0], ((Number) row[1]).longValue());
        }
        return result;
    }

    private Map<UUID, String> names(Set<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, String> names = new HashMap<>();
        userRepository.findAllById(ids).forEach(p -> names.put(p.getId(), p.getFullName()));
        return names;
    }

    private static String name(PlatformUser u) {
        return u == null ? "System" : u.getFullName();
    }

    private List<AuditEntry> history(List<AuditLog> rows, Map<UUID, String> names) {
        return rows.stream().map(a -> new AuditEntry(a.getAction(),
                a.getPerformedBy() == null ? "System" : names.getOrDefault(a.getPerformedBy(), "Unknown user"),
                a.getCreatedAt(), details(a))).toList();
    }

    private Map<String, String> details(AuditLog a) {
        Map<String, String> details = new LinkedHashMap<>();
        addValues(details, a.getOldValue(), "Before: ");
        addValues(details, a.getNewValue(), "");
        return details;
    }

    private void addValues(Map<String, String> into, String json, String prefix) {
        if (json == null || json.isBlank()) {
            return;
        }
        try {
            Map<String, Object> values = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() { });
            values.forEach((k, v) -> {
                if (AUDIT_KEYS.contains(k) && v != null) {
                    into.put(prefix + k, String.valueOf(v));
                }
            });
        } catch (Exception unreadable) {
            // Rows that are not a JSON object are shown without details.
        }
    }

    private static Map<String, Object> roleChange(RoleResponse updated, Set<String> before) {
        Set<String> after = updated.permissionCodes() == null ? before : new HashSet<>(updated.permissionCodes());
        Set<String> added = after.stream().filter(c -> !before.contains(c)).collect(Collectors.toCollection(TreeSet::new));
        Set<String> removed = before.stream().filter(c -> !after.contains(c)).collect(Collectors.toCollection(TreeSet::new));
        return AdminAuditService.values("code", updated.code(), "name", updated.name(), "active", updated.active(),
                "permissionsAdded", added.isEmpty() ? null : String.join(", ", added),
                "permissionsRemoved", removed.isEmpty() ? null : String.join(", ", removed));
    }

    private static Set<String> codes(AccessRole r) {
        return r.getPermissions().stream().map(AccessPermission::getCode).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static Set<String> trimmed(Set<String> codes) {
        return codes == null ? Set.of() : codes.stream().filter(Objects::nonNull).map(String::strip).collect(Collectors.toSet());
    }

    private static String join(Collection<String> codes) {
        return codes == null || codes.isEmpty() ? null : codes.stream().sorted().collect(Collectors.joining(", "));
    }

    private static String lower(String search) {
        if (search == null || search.isBlank()) {
            return null;
        }
        String s = search.strip().toLowerCase(Locale.ROOT);
        return s.length() > 100 ? s.substring(0, 100) : s;
    }

    private static String text(String value, String label, int max, boolean required) {
        String v = value == null ? "" : value.strip();
        if (v.isEmpty()) {
            if (required) {
                throw invalid(label + " is required.");
            }
            return null;
        }
        if (v.length() > max) {
            throw invalid(label + " must be at most " + max + " characters.");
        }
        if (CONTROL.matcher(v.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ')).find()) {
            throw invalid(label + " contains characters that are not allowed.");
        }
        return v;
    }

    private static Instant validity(Instant validUntil) {
        if (validUntil == null) {
            return null;
        }
        Instant now = Instant.now();
        if (!validUntil.isAfter(now)) {
            throw invalid("The end date must be in the future.");
        }
        if (validUntil.isAfter(now.plus(MAX_VALIDITY_DAYS, ChronoUnit.DAYS))) {
            throw invalid("The end date must be within ten years.");
        }
        return validUntil;
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ApiResponseCode.VALIDATION_ERROR, message);
    }

    private static boolean hasAuthority(String authority) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }
}
