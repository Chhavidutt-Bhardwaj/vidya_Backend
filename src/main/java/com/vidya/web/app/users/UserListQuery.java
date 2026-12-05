package com.vidya.web.app.users;

import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.usermanagement.UserManagementViews;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Parsed and sanitized query of the platform user directory ({@code /app/users}). Unknown values are
 * dropped rather than passed on: account type and status must be known enum values (and the type one that
 * is managed here), the role a well-formed code, the sort key one of {@link #SORTS} (mapped to entity
 * properties here, never taken from the request), page size one of {@link #SIZES}.
 */
public record UserListQuery(String q, PlatformRole type, UserStatus status, String role,
                            UserManagementViews.LockFilter lock, String sort, String dir, int page, int size) {

    public static final String PATH = "/app/users";
    public static final int DEFAULT_SIZE = 20;
    public static final Set<Integer> SIZES = Set.of(10, 20, 50);
    private static final int MAX_SEARCH = 100;
    private static final Pattern ROLE = Pattern.compile("^[A-Z][A-Z0-9_]{0,49}$");

    public static final Map<String, String> SORTS = Map.of(
            "name", "firstName",
            "email", "email",
            "status", "status",
            "lastLogin", "lastLoginAt",
            "created", "createdAt");

    public static UserListQuery parse(String q, String type, String status, String role, String lock,
                                      String sort, String dir, Integer page, Integer size) {
        String cleanQ = q == null ? null : q.strip();
        if (cleanQ != null && cleanQ.isEmpty()) {
            cleanQ = null;
        }
        if (cleanQ != null && cleanQ.length() > MAX_SEARCH) {
            cleanQ = cleanQ.substring(0, MAX_SEARCH);
        }
        PlatformRole cleanType = parseEnum(PlatformRole.class, type);
        if (cleanType != null && !UserManagementViews.MANAGED_TYPES.contains(cleanType)) {
            cleanType = null;
        }
        String cleanRole = role != null && ROLE.matcher(role.strip()).matches() ? role.strip() : null;
        UserManagementViews.LockFilter cleanLock = parseEnum(UserManagementViews.LockFilter.class, lock);
        String cleanSort = sort != null && SORTS.containsKey(sort) ? sort : "created";
        String cleanDir = dir == null ? defaultDirFor(cleanSort) : ("asc".equalsIgnoreCase(dir) ? "asc" : "desc");
        int cleanPage = page == null || page < 0 ? 0 : Math.min(page, 100_000);
        int cleanSize = size != null && SIZES.contains(size) ? size : DEFAULT_SIZE;
        return new UserListQuery(cleanQ, cleanType, parseEnum(UserStatus.class, status), cleanRole,
                cleanLock == null ? UserManagementViews.LockFilter.ANY : cleanLock, cleanSort, cleanDir, cleanPage, cleanSize);
    }

    public UserManagementViews.SearchCriteria criteria() {
        return new UserManagementViews.SearchCriteria(q, type == null ? Set.of() : Set.of(type),
                status == null ? Set.of() : Set.of(status), role, lock);
    }

    public Pageable pageable() {
        Sort.Direction direction = "desc".equals(dir) ? Sort.Direction.DESC : Sort.Direction.ASC;
        Sort order = Sort.by(direction, SORTS.get(sort));
        if ("name".equals(sort)) {
            order = order.and(Sort.by(direction, "lastName"));
        }
        return PageRequest.of(page, size, order.and(Sort.by(Sort.Direction.ASC, "userCode"))); // stable paging
    }

    public boolean filtered() {
        return q != null || type != null || status != null || role != null || lock != UserManagementViews.LockFilter.ANY;
    }

    public String defaultDir(String key) {
        return defaultDirFor(key);
    }

    private static String defaultDirFor(String key) {
        return "created".equals(key) || "lastLogin".equals(key) ? "desc" : "asc";
    }

    public String url(String sortKey, String direction, int pageNumber) {
        UriComponentsBuilder b = UriComponentsBuilder.fromPath(PATH);
        if (q != null) {
            b.queryParam("q", q);
        }
        if (type != null) {
            b.queryParam("type", type.name());
        }
        if (status != null) {
            b.queryParam("status", status.name());
        }
        if (role != null) {
            b.queryParam("role", role);
        }
        if (lock != UserManagementViews.LockFilter.ANY) {
            b.queryParam("lock", lock.name());
        }
        if (!"created".equals(sortKey) || !"desc".equals(direction)) {
            b.queryParam("sort", sortKey).queryParam("dir", direction);
        }
        if (size != DEFAULT_SIZE) {
            b.queryParam("size", size);
        }
        if (pageNumber > 0) {
            b.queryParam("page", pageNumber);
        }
        return b.encode().build().toUriString();
    }

    public String sortUrl(String key) {
        String next = key.equals(sort) ? ("asc".equals(dir) ? "desc" : "asc") : defaultDir(key);
        return url(key, next, 0);
    }

    public String ariaSort(String key) {
        if (!key.equals(sort)) {
            return "none";
        }
        return "asc".equals(dir) ? "ascending" : "descending";
    }

    public String pageUrl(int pageNumber) {
        return url(sort, dir, pageNumber);
    }

    public static String statusUrl(UserStatus status) {
        return PATH + "?status=" + status.name();
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }
}
