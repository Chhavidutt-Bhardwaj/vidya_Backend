package com.vidya.web.app.onboarding;

import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.onboarding.management.OnboardingStage;
import com.vidya.master.onboarding.management.OnboardingViews;
import com.vidya.master.payment.entity.PaymentStatus;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The onboarding list's search, filters, sort and page, parsed from untrusted query parameters.
 * Unknown values are ignored (treated as "no filter" / default sort), sort keys are whitelisted, the page
 * size is bounded, and dates are interpreted as calendar days in India time.
 *
 * @param payment "NONE", a {@link PaymentStatus} name, or null
 * @param dateError a message when a date could not be used (shown next to the filters)
 */
public record OnboardingListQuery(String q, OnboardingStage stage, OnboardingStatus status, String plan,
                                  String payment, LocalDate from, LocalDate to, String sort, String dir,
                                  int page, int size, String dateError) {

    public static final String PATH = "/app/onboarding";
    public static final int DEFAULT_SIZE = 20;
    public static final Set<Integer> SIZES = Set.of(10, 20, 50);
    private static final int MAX_SEARCH = 100;
    private static final Pattern PLAN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,49}$");
    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    private static final LocalDate MIN_DATE = LocalDate.of(2000, 1, 1);
    private static final LocalDate MAX_DATE = LocalDate.of(2100, 12, 31);

    /** Whitelisted sort keys and the entity property each maps to. */
    public static final Map<String, String> SORTS = Map.of(
            "applied", "startedAt",
            "updated", "updatedAt",
            "name", "school.schoolName",
            "code", "onboardingCode",
            "status", "status");

    public static OnboardingListQuery parse(String q, String stage, String status, String plan, String payment,
                                            String from, String to, String sort, String dir, Integer page,
                                            Integer size) {
        String cleanQ = q == null ? null : q.strip();
        if (cleanQ != null && cleanQ.isEmpty()) {
            cleanQ = null;
        }
        if (cleanQ != null && cleanQ.length() > MAX_SEARCH) {
            cleanQ = cleanQ.substring(0, MAX_SEARCH);
        }
        String cleanPlan = plan != null && PLAN.matcher(plan.strip()).matches() ? plan.strip() : null;
        String cleanPayment = null;
        if (payment != null && !payment.isBlank()) {
            String p = payment.strip().toUpperCase(Locale.ROOT);
            cleanPayment = "NONE".equals(p) || parseEnum(PaymentStatus.class, p) != null ? p : null;
        }
        String dateError = null;
        LocalDate cleanFrom = parseDate(from);
        LocalDate cleanTo = parseDate(to);
        if ((from != null && !from.isBlank() && cleanFrom == null) || (to != null && !to.isBlank() && cleanTo == null)) {
            dateError = "Dates must be valid calendar dates (YYYY-MM-DD). The invalid date was ignored.";
        }
        if (cleanFrom != null && cleanTo != null && cleanFrom.isAfter(cleanTo)) {
            dateError = "The start date was after the end date, so the date filter was ignored.";
            cleanFrom = null;
            cleanTo = null;
        }
        String cleanSort = sort != null && SORTS.containsKey(sort) ? sort : "applied";
        String cleanDir = dir == null ? ("applied".equals(cleanSort) || "updated".equals(cleanSort) ? "desc" : "asc")
                : ("asc".equalsIgnoreCase(dir) ? "asc" : "desc");
        int cleanPage = page == null || page < 0 ? 0 : Math.min(page, 100_000);
        int cleanSize = size != null && SIZES.contains(size) ? size : DEFAULT_SIZE;
        return new OnboardingListQuery(cleanQ, parseEnum(OnboardingStage.class, stage),
                parseEnum(OnboardingStatus.class, status), cleanPlan, cleanPayment, cleanFrom, cleanTo,
                cleanSort, cleanDir, cleanPage, cleanSize, dateError);
    }

    /** The statuses the stage and status filters leave (never empty when unfiltered; may be empty if they conflict). */
    public Set<OnboardingStatus> statuses() {
        Set<OnboardingStatus> result = stage != null ? EnumSet.copyOf(stage.statuses()) : EnumSet.allOf(OnboardingStatus.class);
        if (status != null) {
            result.retainAll(Set.of(status));
        }
        return result;
    }

    public OnboardingViews.SearchCriteria criteria() {
        OnboardingViews.PaymentFilter paymentFilter = payment == null ? OnboardingViews.PaymentFilter.ANY
                : "NONE".equals(payment) ? OnboardingViews.PaymentFilter.NONE
                : OnboardingViews.PaymentFilter.of(PaymentStatus.valueOf(payment));
        return new OnboardingViews.SearchCriteria(q, statuses(),
                from == null ? null : from.atStartOfDay(ZONE).toInstant(),
                to == null ? null : to.plusDays(1).atStartOfDay(ZONE).toInstant(),
                plan, paymentFilter);
    }

    public Pageable pageable() {
        Sort.Direction direction = "desc".equals(dir) ? Sort.Direction.DESC : Sort.Direction.ASC;
        Sort order = Sort.by(direction, SORTS.get(sort));
        if (!"code".equals(sort)) {
            order = order.and(Sort.by(Sort.Direction.ASC, "onboardingCode")); // stable paging
        }
        return PageRequest.of(page, size, order);
    }

    public boolean filtered() {
        return q != null || stage != null || status != null || plan != null || payment != null || from != null || to != null;
    }

    public String defaultDir(String key) {
        return "applied".equals(key) || "updated".equals(key) ? "desc" : "asc";
    }

    /** Link to this list with the same search and filters, the given sort and page. */
    public String url(String sortKey, String direction, int pageNumber) {
        UriComponentsBuilder b = UriComponentsBuilder.fromPath(PATH);
        if (q != null) {
            b.queryParam("q", q);
        }
        if (stage != null) {
            b.queryParam("stage", stage.name());
        }
        if (status != null) {
            b.queryParam("status", status.name());
        }
        if (plan != null) {
            b.queryParam("plan", plan);
        }
        if (payment != null) {
            b.queryParam("payment", payment);
        }
        if (from != null) {
            b.queryParam("from", from.toString());
        }
        if (to != null) {
            b.queryParam("to", to.toString());
        }
        if (!"applied".equals(sortKey) || !"desc".equals(direction)) {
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

    /** Link to the list filtered by one stage only (overview cards); {@code null} = unfiltered list. */
    public static String stageUrl(OnboardingStage stage) {
        return stage == null ? PATH : PATH + "?stage=" + stage.name();
    }

    private static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            LocalDate d = LocalDate.parse(value.strip());
            return d.isBefore(MIN_DATE) || d.isAfter(MAX_DATE) ? null : d;
        } catch (DateTimeParseException invalid) {
            return null;
        }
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
