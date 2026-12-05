package com.vidya.web.app.school;

import com.vidya.master.school.entity.SchoolBoard;
import com.vidya.master.school.entity.SchoolStatus;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The school list's search, filters, sort and page, parsed from untrusted query parameters.
 * Unknown values are ignored (treated as "no filter" / default sort) instead of failing, sort keys are
 * whitelisted (never passed through as entity property names) and the page size is bounded.
 */
public record SchoolListQuery(String q, SchoolStatus status, SchoolBoard board, String sort, String dir,
                              int page, int size) {

    public static final int DEFAULT_SIZE = 20;
    public static final Set<Integer> SIZES = Set.of(10, 20, 50);
    private static final int MAX_SEARCH = 100;

    /** Whitelisted sort keys and the entity property each maps to. */
    public static final Map<String, String> SORTS = Map.of(
            "name", "schoolName",
            "code", "schoolCode",
            "registered", "createdAt",
            "status", "status");

    public static SchoolListQuery parse(String q, String status, String board, String sort, String dir,
                                        Integer page, Integer size) {
        String cleanQ = q == null ? null : q.strip();
        if (cleanQ != null && cleanQ.isEmpty()) {
            cleanQ = null;
        }
        if (cleanQ != null && cleanQ.length() > MAX_SEARCH) {
            cleanQ = cleanQ.substring(0, MAX_SEARCH);
        }
        String cleanSort = sort != null && SORTS.containsKey(sort) ? sort : "name";
        String cleanDir = "desc".equalsIgnoreCase(dir) ? "desc" : "asc";
        int cleanPage = page == null || page < 0 ? 0 : Math.min(page, 100_000);
        int cleanSize = size != null && SIZES.contains(size) ? size : DEFAULT_SIZE;
        return new SchoolListQuery(cleanQ, parseEnum(SchoolStatus.class, status), parseEnum(SchoolBoard.class, board),
                cleanSort, cleanDir, cleanPage, cleanSize);
    }

    public Pageable pageable() {
        Sort.Direction direction = "desc".equals(dir) ? Sort.Direction.DESC : Sort.Direction.ASC;
        Sort order = Sort.by(direction, SORTS.get(sort));
        if (!"code".equals(sort)) {
            order = order.and(Sort.by(Sort.Direction.ASC, "schoolCode")); // stable paging
        }
        return PageRequest.of(page, size, order);
    }

    public boolean filtered() {
        return q != null || status != null || board != null;
    }

    /** Link to this list with the same search and filters, the given sort and page. */
    public String url(String sortKey, String direction, int pageNumber) {
        UriComponentsBuilder b = UriComponentsBuilder.fromPath("/app/schools");
        if (q != null) {
            b.queryParam("q", q);
        }
        if (status != null) {
            b.queryParam("status", status.name());
        }
        if (board != null) {
            b.queryParam("board", board.name());
        }
        if (!"name".equals(sortKey) || !"asc".equals(direction)) {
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

    /** Link that sorts by {@code key} (toggling the direction when already sorted by it), back on page 1. */
    public String sortUrl(String key) {
        String nextDir = key.equals(sort) && "asc".equals(dir) ? "desc" : "asc";
        return url(key, nextDir, 0);
    }

    /** {@code aria-sort} value for a column. */
    public String ariaSort(String key) {
        if (!key.equals(sort)) {
            return "none";
        }
        return "asc".equals(dir) ? "ascending" : "descending";
    }

    public String pageUrl(int pageNumber) {
        return url(sort, dir, pageNumber);
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }
}
