package com.vidya.security.usermanagement;

import com.vidya.security.access.entity.UserRoleAssignment;
import com.vidya.security.access.repository.UserRoleAssignmentRepository;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.repository.PlatformUserRepository;
import com.vidya.security.usermanagement.UserManagementViews.SearchCriteria;
import com.vidya.security.usermanagement.UserManagementViews.UserRow;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The platform and community accounts directory query (filtering, sorting and paging in the database, roles
 * batch-loaded). Shared by Platform User Management and Platform Access Management; it does not authorize:
 * every caller is a service method that already did.
 */
@Component
@RequiredArgsConstructor
public class PlatformUserDirectory {

    private final PlatformUserRepository userRepository;
    private final UserRoleAssignmentRepository assignmentRepository;

    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public Page<UserRow> search(SearchCriteria c, Pageable pageable) {
        Set<PlatformRole> types = new HashSet<>(UserManagementViews.MANAGED_TYPES);
        if (c.accountTypes() != null && !c.accountTypes().isEmpty()) {
            types.retainAll(c.accountTypes());
        }
        Set<UserStatus> statuses = c.statuses() == null || c.statuses().isEmpty() ? Set.of(UserStatus.values()) : c.statuses();
        if (types.isEmpty()) {
            return Page.empty(pageable);
        }
        String search = c.search() == null || c.search().isBlank() ? null : c.search().strip().toLowerCase(Locale.ROOT);
        String lock = (c.lock() == null ? UserManagementViews.LockFilter.ANY : c.lock()).name();
        Instant now = Instant.now();
        Page<PlatformUser> page = userRepository.search(types, statuses, search, c.roleCode(), lock, now, pageable);

        List<UUID> ids = page.getContent().stream().map(PlatformUser::getId).toList();
        Map<UUID, List<String>> assigned = new HashMap<>();
        if (!ids.isEmpty()) {
            for (UserRoleAssignment a : assignmentRepository.findByUserIdInWithRole(ids)) {
                if (a.isEffective(now)) {
                    assigned.computeIfAbsent(a.getUserId(), k -> new ArrayList<>()).add(a.getRole().getCode());
                }
            }
        }
        return page.map(u -> {
            List<String> roles = new ArrayList<>();
            roles.add(u.getPlatformRole().name());
            assigned.getOrDefault(u.getId(), List.of()).stream().sorted().forEach(roles::add);
            return new UserRow(u.getUserCode(), u.getFullName(), u.getEmail(), u.getPlatformRole(),
                    u.getPlatformRole().getScope(), u.getStatus(), u.isAccountLocked() && u.getLockedUntil() != null,
                    u.getLockedUntil(), u.getLastLoginAt(), u.getCreatedAt(), List.copyOf(roles));
        });
    }
}
