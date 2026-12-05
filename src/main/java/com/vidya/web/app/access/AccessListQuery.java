package com.vidya.web.app.access;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Search, filter, sort and paging state of an Access Management list (roles, permissions, users, overrides).
 * Only validated values are kept: filters are already parsed by the controller, sort keys come from a fixed
 * map of entity properties, page sizes from a fixed list. Links are rebuilt from these values only.
 */
public final class AccessListQuery {

    public static final List<Integer> SIZES = List.of(10, 20, 50);
    public static final int DEFAULT_SIZE = 20;
    static final int MAX_SEARCH = 100;

    private final String path;
    private final String q;
    private final Map<String, String> filters;
    private final Map<String, List<String>> sorts;
    private final String defaultSort;
    private final String defaultDir;
    private final String sort;
    private final String dir;
    private final int page;
    private final int size;

    private AccessListQuery(String path, String q, Map<String, String> filters, Map<String, List<String>> sorts,
                            String defaultSort, String defaultDir, String sort, String dir, int page, int size) {
        this.path = path;
        this.q = q;
        this.filters = filters;
        this.sorts = sorts;
        this.defaultSort = defaultSort;
        this.defaultDir = defaultDir;
        this.sort = sort;
        this.dir = dir;
        this.page = page;
        this.size = size;
    }

    /**
     * @param sorts sort key → entity properties (first is the main one); unknown keys fall back to the default
     * @param filters already-validated filter values by parameter name (null values are dropped)
     */
    public static AccessListQuery of(String path, String q, Map<String, String> filters, Map<String, List<String>> sorts,
                                     String defaultSort, String defaultDir, String sort, String dir, Integer page, Integer size) {
        String search = q == null || q.isBlank() ? null : q.strip();
        if (search != null && search.length() > MAX_SEARCH) {
            search = search.substring(0, MAX_SEARCH);
        }
        Map<String, String> kept = new LinkedHashMap<>();
        filters.forEach((k, v) -> {
            if (v != null) {
                kept.put(k, v);
            }
        });
        String s = sort != null && sorts.containsKey(sort) ? sort : defaultSort;
        String d = "asc".equalsIgnoreCase(dir) ? "asc" : "desc".equalsIgnoreCase(dir) ? "desc"
                : s.equals(defaultSort) ? defaultDir : "asc";
        int p = page == null || page < 0 ? 0 : Math.min(page, 10_000);
        int z = size != null && SIZES.contains(size) ? size : DEFAULT_SIZE;
        return new AccessListQuery(path, search, Map.copyOf(kept), sorts, defaultSort, defaultDir, s, d, p, z);
    }

    public String getQ() {
        return q;
    }

    public String q() {
        return q;
    }

    public String filter(String name) {
        return filters.get(name);
    }

    public String sort() {
        return sort;
    }

    public String dir() {
        return dir;
    }

    public int page() {
        return page;
    }

    public int size() {
        return size;
    }

    public boolean filtered() {
        return q != null || !filters.isEmpty();
    }

    public Pageable pageable() {
        Sort.Direction direction = "asc".equals(dir) ? Sort.Direction.ASC : Sort.Direction.DESC;
        Sort s = Sort.unsorted();
        for (String property : sorts.get(sort)) {
            s = s.and(Sort.by(direction, property));
        }
        return PageRequest.of(page, size, s);
    }

    public String url(String sortKey, String direction, int pageNumber) {
        UriComponentsBuilder b = UriComponentsBuilder.fromPath(path);
        if (q != null) {
            b.queryParam("q", q);
        }
        filters.forEach(b::queryParam);
        if (!defaultSort.equals(sortKey) || !defaultDir.equals(direction)) {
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
        String next = key.equals(sort) ? ("asc".equals(dir) ? "desc" : "asc") : (key.equals(defaultSort) ? defaultDir : "asc");
        return url(key, next, 0);
    }

    public String ariaSort(String key) {
        return key.equals(sort) ? ("asc".equals(dir) ? "ascending" : "descending") : "none";
    }

    public String pageUrl(int pageNumber) {
        return url(sort, dir, Math.max(0, pageNumber));
    }

    public boolean sortDefault() {
        return defaultSort.equals(sort) && defaultDir.equals(dir);
    }

    public String path() {
        return path;
    }
}
