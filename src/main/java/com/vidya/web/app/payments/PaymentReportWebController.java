package com.vidya.web.app.payments;

import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.management.PaymentManagementViews.SchoolRef;
import com.vidya.master.payment.reporting.PaymentReconciliationService;
import com.vidya.master.payment.reporting.PaymentReportService;
import com.vidya.master.payment.reporting.PaymentReportViews.PaymentHistory;
import com.vidya.master.payment.reporting.PaymentReportViews.RefundRow;
import com.vidya.master.payment.reporting.PaymentReportViews.ReportFilter;
import com.vidya.master.payment.reporting.PaymentReportViews.SchoolRow;
import com.vidya.master.payment.reporting.PaymentReportViews.Summary;
import com.vidya.master.payment.reporting.ReconciliationViews;
import com.vidya.master.payment.reporting.ReconciliationViews.Counts;
import com.vidya.master.payment.reporting.ReconciliationViews.Criteria;
import com.vidya.master.payment.reporting.ReconciliationViews.ExceptionRow;
import com.vidya.master.payment.reporting.ReconciliationViews.ExceptionType;
import com.vidya.master.payment.security.PaymentAccess;
import com.vidya.web.app.access.AccessListQuery;
import com.vidya.web.app.school.SchoolViewHelper;
import com.vidya.web.app.subscriptions.SubscriptionViewHelper;
import com.vidya.web.error.WebPageNotFoundException;
import com.vidya.web.layout.WebPage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Read-only payment reports ({@code /app/payments/reports}), their CSV exports, payment histories of a subscription or
 * onboarding application, and the reconciliation report ({@code /app/payments/reconciliation}).
 *
 * <p>Every handler is a GET authorized with {@link PaymentAccess#PLATFORM_READ} ({@code PAYMENT_READ} on a platform
 * account); the report and reconciliation services check the same rule again. There are no forms that change anything and
 * no operation buttons. Query parameters are untrusted: dates use the payment directory's parser and bounds, the school is
 * looked up by a validated code, enums and currency are parsed, sort keys and page sizes come from fixed lists. An export
 * uses exactly the filters its page shows.
 */
@Slf4j
@Controller
@RequestMapping(PaymentWebController.PATH)
@RequiredArgsConstructor
public class PaymentReportWebController {

    public static final String REPORTS = PaymentWebController.PATH + "/reports";
    public static final String RECONCILIATION = PaymentWebController.PATH + "/reconciliation";

    /** Report tabs, in page order; the first is the default. */
    static final List<String> VIEWS = List.of("summary", "snapshot", "providers", "schools", "refunds");
    /** Exports and their file names. */
    static final Map<String, String> EXPORTS = Map.of("summary", "payment-summary.csv", "providers", "payment-providers.csv",
            "schools", "payment-schools.csv", "refunds", "payment-refunds.csv");
    /** Most rows written by one export. */
    static final int EXPORT_LIMIT = 50_000;
    private static final int EXPORT_BATCH = 500;

    private static final Pattern SCHOOL_CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,49}");
    private static final Pattern CURRENCY = Pattern.compile("[A-Za-z]{3}");
    private static final Pattern ONBOARDING_CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,49}");

    static final Map<String, List<String>> SCHOOL_SORTS = Map.of(
            "actual", List.of("actual"), "simulated", List.of("simulated"), "initiated", List.of("initiated"),
            "school", List.of("school"));
    private static final Map<String, List<String>> NO_SORT = Map.of("default", List.of("default"));
    static final Map<String, List<String>> EXCEPTION_SORTS = Map.of(
            "severity", List.of("severity"), "oldest", List.of("oldest"), "newest", List.of("newest"));

    private final PaymentReportService reports;
    private final PaymentReconciliationService reconciliation;
    private final SchoolViewHelper viewHelper;
    private final SubscriptionViewHelper subscriptionViewHelper;

    @ModelAttribute("vh")
    public SchoolViewHelper vh() {
        return viewHelper;
    }

    @ModelAttribute("sv")
    public SubscriptionViewHelper sv() {
        return subscriptionViewHelper;
    }

    // ============================== filters ==============================

    /**
     * Validated report filters. {@code params} are the values kept in links (only valid ones); {@code schoolMissing} means
     * a well-formed school code matched no school, so the report is empty.
     */
    record Filters(ReportFilter filter, Map<String, String> params, SchoolRef school, boolean schoolMissing,
                   String dateError, String schoolError, String currencyError) {
    }

    Filters filters(String from, String to, String school, String provider, String currency) {
        String dateError = null;
        LocalDate fromDate = PaymentWebController.parseDate(from);
        LocalDate toDate = PaymentWebController.parseDate(to);
        if ((from != null && !from.isBlank() && fromDate == null) || (to != null && !to.isBlank() && toDate == null)) {
            dateError = "Dates must be valid calendar dates (YYYY-MM-DD) between 2000 and 2100. The invalid date was ignored.";
        }
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            dateError = "The start date was after the end date, so the date filter was ignored.";
            fromDate = null;
            toDate = null;
        }
        PaymentProvider pr = parseEnum(PaymentProvider.class, provider);

        String cur = null;
        String currencyError = null;
        if (currency != null && !currency.isBlank()) {
            if (CURRENCY.matcher(currency.strip()).matches()) {
                cur = currency.strip().toUpperCase(Locale.ROOT);
            } else {
                currencyError = "A currency is a three-letter code such as INR. The currency filter was ignored.";
            }
        }

        String schoolCode = school == null || school.isBlank() ? null : school.strip();
        SchoolRef schoolRef = null;
        String schoolError = null;
        if (schoolCode != null) {
            schoolRef = SCHOOL_CODE.matcher(schoolCode).matches() ? reports.school(schoolCode).orElse(null) : null;
            if (schoolRef == null) {
                schoolError = "No school was found with that code, so no payments are shown.";
                schoolCode = schoolCode.length() > 50 ? schoolCode.substring(0, 50) : schoolCode;
            }
        }

        Map<String, String> params = new LinkedHashMap<>();
        params.put("from", fromDate == null ? null : fromDate.toString());
        params.put("to", toDate == null ? null : toDate.toString());
        params.put("school", schoolCode);
        params.put("provider", pr == null ? null : pr.name());
        params.put("currency", cur);
        return new Filters(new ReportFilter(fromDate, toDate, schoolRef == null ? null : schoolRef.id(), pr, cur), params,
                schoolRef, schoolError != null, dateError, schoolError, currencyError);
    }

    private static String url(String path, Map<String, String> params, Map<String, String> extra) {
        UriComponentsBuilder b = UriComponentsBuilder.fromPath(path);
        params.forEach((k, v) -> {
            if (v != null) {
                b.queryParam(k, v);
            }
        });
        extra.forEach((k, v) -> {
            if (v != null) {
                b.queryParam(k, v);
            }
        });
        return b.encode().build().toUriString();
    }

    // ============================== reports ==============================

    @GetMapping("/reports")
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    public String reports(@RequestParam(required = false) String view, @RequestParam(required = false) String from,
                          @RequestParam(required = false) String to, @RequestParam(required = false) String school,
                          @RequestParam(required = false) String provider, @RequestParam(required = false) String currency,
                          @RequestParam(required = false) String sort, @RequestParam(required = false) String dir,
                          @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
                          Model model) {
        String v = view != null && VIEWS.contains(view.strip().toLowerCase(Locale.ROOT)) ? view.strip().toLowerCase(Locale.ROOT)
                : VIEWS.get(0);
        Filters f = filters(from, to, school, provider, currency);
        Map<String, String> linkParams = new LinkedHashMap<>(f.params());
        linkParams.put("view", v.equals(VIEWS.get(0)) ? null : v);
        AccessListQuery query = AccessListQuery.of(REPORTS, null, linkParams,
                "schools".equals(v) ? SCHOOL_SORTS : NO_SORT, "schools".equals(v) ? "actual" : "default", "desc",
                sort, dir, page, size);

        boolean failed = false;
        try {
            if (f.schoolMissing()) {
                model.addAttribute("summary", new Summary(reports.gatewaysLive(), List.of(), List.of()));
                model.addAttribute("snapshot", List.of());
                model.addAttribute("rows", Page.empty(PageRequest.of(query.page(), query.size())));
            } else {
                switch (v) {
                    case "snapshot" -> model.addAttribute("snapshot", reports.snapshot(f.filter()));
                    case "schools" -> model.addAttribute("rows", reports.schools(f.filter(), query.sort(),
                            "asc".equals(query.dir()), PageRequest.of(query.page(), query.size())));
                    case "refunds" -> {
                        model.addAttribute("summary", reports.summary(f.filter()));
                        model.addAttribute("rows", reports.refunds(f.filter(), PageRequest.of(query.page(), query.size())));
                    }
                    default -> model.addAttribute("summary", reports.summary(f.filter()));
                }
            }
        } catch (DataAccessException ex) {
            log.error("Payment report {} could not be loaded", v, ex);
            failed = true;
        }

        Map<String, String> tabs = new LinkedHashMap<>();
        for (String t : VIEWS) {
            Map<String, String> extra = new LinkedHashMap<>();
            extra.put("view", t.equals(VIEWS.get(0)) ? null : t);
            tabs.put(t, url(REPORTS, f.params(), extra));
        }
        Map<String, String> exports = new LinkedHashMap<>();
        for (String kind : List.of("summary", "providers", "schools", "refunds")) {
            exports.put(kind, url(REPORTS + "/export/" + kind, f.params(), Map.of()));
        }
        model.addAttribute("view", v);
        model.addAttribute("tabs", tabs);
        model.addAttribute("exports", exports);
        model.addAttribute("query", query);
        model.addAttribute("filters", f);
        model.addAttribute("failed", failed);
        model.addAttribute("gatewaysLive", reports.gatewaysLive());
        model.addAttribute("providers", PaymentProvider.values());
        model.addAttribute("pageSizes", AccessListQuery.SIZES);
        model.addAttribute("page", new WebPage("Payments", "Payment reports",
                "Collections, refunds and payment activity by period, provider and school. Read only.",
                PaymentWebController.NAV_KEY, List.of(new WebPage.Crumb("Payments", PaymentWebController.PATH),
                new WebPage.Crumb("Reports", null))));
        return "app/payments/reports";
    }

    @GetMapping("/reports/export/{kind}")
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    public ResponseEntity<byte[]> export(@PathVariable String kind, @RequestParam(required = false) String from,
                                         @RequestParam(required = false) String to, @RequestParam(required = false) String school,
                                         @RequestParam(required = false) String provider,
                                         @RequestParam(required = false) String currency) {
        String file = EXPORTS.get(kind);
        if (file == null) {
            throw new WebPageNotFoundException();
        }
        Filters f = filters(from, to, school, provider, currency);
        String csv = switch (kind) {
            case "summary" -> PaymentReportCsv.summary(f.filter(), f.schoolMissing()
                    ? new Summary(reports.gatewaysLive(), List.of(), List.of()) : reports.summary(f.filter()));
            case "providers" -> PaymentReportCsv.providers(f.filter(), f.schoolMissing() ? List.of()
                    : reports.summary(f.filter()).providers());
            case "schools" -> schoolsCsv(f);
            default -> refundsCsv(f);
        };
        byte[] body = ("﻿" + csv).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file + "\"")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(body);
    }

    private String schoolsCsv(Filters f) {
        StringBuilder out = new StringBuilder(PaymentReportCsv.schoolsHeader());
        if (f.schoolMissing()) {
            return out.toString();
        }
        int written = 0;
        for (int p = 0; written < EXPORT_LIMIT; p++) {
            Page<SchoolRow> rows = reports.schools(f.filter(), "actual", false, PageRequest.of(p, EXPORT_BATCH));
            List<SchoolRow> content = rows.getContent().subList(0, Math.min(rows.getNumberOfElements(), EXPORT_LIMIT - written));
            PaymentReportCsv.schools(out, f.filter(), content);
            written += content.size();
            if (!rows.hasNext()) {
                return out.toString();
            }
        }
        PaymentReportCsv.truncated(out, EXPORT_LIMIT);
        return out.toString();
    }

    private String refundsCsv(Filters f) {
        StringBuilder out = new StringBuilder(PaymentReportCsv.refundsHeader());
        if (f.schoolMissing()) {
            return out.toString();
        }
        int written = 0;
        for (int p = 0; written < EXPORT_LIMIT; p++) {
            Page<RefundRow> rows = reports.refunds(f.filter(), PageRequest.of(p, EXPORT_BATCH));
            List<RefundRow> content = rows.getContent().subList(0, Math.min(rows.getNumberOfElements(), EXPORT_LIMIT - written));
            PaymentReportCsv.refunds(out, content);
            written += content.size();
            if (!rows.hasNext()) {
                return out.toString();
            }
        }
        PaymentReportCsv.truncated(out, EXPORT_LIMIT);
        return out.toString();
    }

    // ============================== histories (R4 / R5) ==============================

    @GetMapping("/reports/subscriptions/{id}")
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    public String subscriptionHistory(@PathVariable String id, Model model) {
        UUID subscriptionId = parseUuid(id);
        if (subscriptionId == null) {
            throw new WebPageNotFoundException();
        }
        return history(reports.subscriptionHistory(subscriptionId).orElseThrow(WebPageNotFoundException::new), model);
    }

    @GetMapping("/reports/onboarding/{code}")
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    public String onboardingHistory(@PathVariable String code, Model model) {
        if (code == null || !ONBOARDING_CODE.matcher(code.strip()).matches()) {
            throw new WebPageNotFoundException();
        }
        return history(reports.onboardingHistory(code).orElseThrow(WebPageNotFoundException::new), model);
    }

    private String history(PaymentHistory h, Model model) {
        String what = "subscription".equals(h.kind()) ? "Subscription " : "Application ";
        model.addAttribute("h", h);
        model.addAttribute("gatewaysLive", reports.gatewaysLive());
        model.addAttribute("page", new WebPage("Payment reports", what + h.code() + " payments",
                (h.school() == null || h.school().name() == null ? "" : h.school().name()) + " · payment history, newest first",
                PaymentWebController.NAV_KEY, List.of(new WebPage.Crumb("Payments", PaymentWebController.PATH),
                new WebPage.Crumb("Reports", REPORTS), new WebPage.Crumb(what + h.code(), null))));
        return "app/payments/history";
    }

    // ============================== reconciliation ==============================

    @GetMapping("/reconciliation")
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    public String reconciliation(@RequestParam(required = false) String type, @RequestParam(required = false) String from,
                                 @RequestParam(required = false) String to, @RequestParam(required = false) String school,
                                 @RequestParam(required = false) String provider, @RequestParam(required = false) Integer stuck,
                                 @RequestParam(required = false) String sort, @RequestParam(required = false) Integer page,
                                 @RequestParam(required = false) Integer size, Model model) {
        Filters f = filters(from, to, school, provider, null);
        ExceptionType t = parseEnum(ExceptionType.class, type);
        int stuckHours = stuck != null && PaymentReconciliationService.STUCK_HOURS.contains(stuck) ? stuck
                : PaymentReconciliationService.STUCK_HOURS.get(0);

        Map<String, String> params = new LinkedHashMap<>(f.params());
        params.remove("currency");
        params.put("type", t == null ? null : t.name());
        params.put("stuck", stuckHours == PaymentReconciliationService.STUCK_HOURS.get(0) ? null : Integer.toString(stuckHours));
        AccessListQuery query = AccessListQuery.of(RECONCILIATION, null, params, EXCEPTION_SORTS, "severity", "asc",
                sort, null, page, size);
        ReconciliationViews.Sort order = ReconciliationViews.Sort.valueOf(query.sort().toUpperCase(Locale.ROOT));

        Criteria criteria = new Criteria(t, f.filter().schoolId(), f.filter().provider(), f.filter().from(), f.filter().to(),
                stuckHours);
        Page<ExceptionRow> rows = null;
        Counts counts = null;
        try {
            if (f.schoolMissing()) {
                rows = Page.empty(PageRequest.of(query.page(), query.size()));
                counts = new Counts(Map.of());
            } else {
                counts = reconciliation.counts(criteria);
                rows = reconciliation.exceptions(criteria, order, PageRequest.of(query.page(), query.size()));
            }
        } catch (DataAccessException ex) {
            log.error("Payment reconciliation could not be loaded", ex);
        }

        Map<String, String> sortUrls = new LinkedHashMap<>();
        for (String key : List.of("severity", "oldest", "newest")) {
            sortUrls.put(key, query.url(key, "asc", 0));
        }
        model.addAttribute("query", query);
        model.addAttribute("rows", rows);
        model.addAttribute("counts", counts);
        model.addAttribute("filters", f);
        model.addAttribute("type", t);
        model.addAttribute("types", ReconciliationViews.types());
        model.addAttribute("severities", ReconciliationViews.Severity.values());
        Map<ReconciliationViews.Severity, String> tones = new java.util.EnumMap<>(ReconciliationViews.Severity.class);
        for (ReconciliationViews.Severity sev : ReconciliationViews.Severity.values()) {
            tones.put(sev, severityTone(sev));
        }
        model.addAttribute("severityTones", tones);
        model.addAttribute("thresholds", reconciliation.thresholds(stuckHours));
        model.addAttribute("stuckHours", stuckHours);
        model.addAttribute("stuckChoices", PaymentReconciliationService.STUCK_HOURS);
        model.addAttribute("sortUrls", sortUrls);
        model.addAttribute("gatewaysLive", reports.gatewaysLive());
        model.addAttribute("providers", PaymentProvider.values());
        model.addAttribute("pageSizes", AccessListQuery.SIZES);
        model.addAttribute("page", new WebPage("Payments", "Payment reconciliation",
                "Payments and applications whose records disagree or need a check. Read only; nothing is changed here.",
                PaymentWebController.NAV_KEY, List.of(new WebPage.Crumb("Payments", PaymentWebController.PATH),
                new WebPage.Crumb("Reconciliation", null))));
        return "app/payments/reconciliation";
    }

    // ============================== view helpers ==============================

    /** CSS tone of a severity. */
    public static String severityTone(ReconciliationViews.Severity severity) {
        return switch (severity) {
            case CRITICAL -> "danger";
            case WARNING -> "warning";
            case REVIEW -> "neutral";
        };
    }

    // ============================== parsing ==============================

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.strip());
        } catch (IllegalArgumentException invalid) {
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
