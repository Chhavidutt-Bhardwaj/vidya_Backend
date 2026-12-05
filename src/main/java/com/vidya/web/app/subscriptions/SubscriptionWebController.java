package com.vidya.web.app.subscriptions;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.master.subscription.management.PlatformSubscriptionManagementService;
import com.vidya.master.subscription.management.SubscriptionManagementAccess;
import com.vidya.master.subscription.management.SubscriptionManagementViews;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Preview;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Report;
import com.vidya.master.subscription.management.SubscriptionManagementViews.SubscribeCommand;
import com.vidya.master.subscription.management.SubscriptionManagementViews.SubscribeContext;
import com.vidya.master.subscription.management.SubscriptionManagementViews.SubscriptionDetail;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.web.app.access.AccessListQuery;
import com.vidya.web.app.plans.PlanViewHelper;
import com.vidya.web.app.school.SchoolViewHelper;
import com.vidya.web.error.WebPageNotFoundException;
import com.vidya.web.layout.WebPage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * School subscription pages ({@code /app/subscriptions}): directory with date reports and duplicate reporting,
 * subscription details, new subscriptions, cancel, suspend, reactivate, renew, change plan and school feature
 * overrides.
 *
 * <p>Pages are authorized with {@link SubscriptionManagementAccess#READ}, changes with
 * {@link SubscriptionManagementAccess#MANAGE}; the service authorizes again and applies every rule. Subscriptions
 * and plans are addressed by id and loaded on the server; amounts are always calculated on the server (the preview
 * shown before confirming is recalculated when the change is saved). Every form posts with CSRF protection and
 * every change form carries the row version it was shown with.
 */
@Slf4j
@Controller
@RequestMapping(SubscriptionWebController.PATH)
@RequiredArgsConstructor
public class SubscriptionWebController {

    public static final String PATH = "/app/subscriptions";
    public static final String NAV_KEY = "school-subscriptions";

    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    private static final Map<String, List<String>> SORTS = Map.of(
            "created", List.of("createdAt", "subscriptionCode"), "code", List.of("subscriptionCode"),
            "start", List.of("startDate", "subscriptionCode"), "end", List.of("endDate", "subscriptionCode"),
            "status", List.of("status", "subscriptionCode"), "plan", List.of("planCode", "planVersion", "subscriptionCode"),
            "amount", List.of("finalAmount", "subscriptionCode"));

    private final PlatformSubscriptionManagementService subscriptions;
    private final SchoolViewHelper viewHelper;
    private final PlanViewHelper planViewHelper;
    private final SubscriptionViewHelper subscriptionViewHelper;

    @ModelAttribute("vh")
    public SchoolViewHelper vh() {
        return viewHelper;
    }

    @ModelAttribute("pv")
    public PlanViewHelper pv() {
        return planViewHelper;
    }

    @ModelAttribute("sv")
    public SubscriptionViewHelper sv() {
        return subscriptionViewHelper;
    }

    // ============================== directory ==============================

    @GetMapping
    @PreAuthorize(SubscriptionManagementAccess.READ)
    public String list(@RequestParam(required = false) String q, @RequestParam(required = false) String status,
                       @RequestParam(required = false) String plan, @RequestParam(required = false) String cycle,
                       @RequestParam(required = false) String report, @RequestParam(required = false) String sort,
                       @RequestParam(required = false) String dir, @RequestParam(required = false) Integer page,
                       @RequestParam(required = false) Integer size, @AuthenticationPrincipal PlatformUserDetails viewer,
                       Model model) {
        SubscriptionStatus st = parseEnum(SubscriptionStatus.class, status);
        BillingCycle cy = parseEnum(BillingCycle.class, cycle);
        Report rp = parseEnum(Report.class, report);
        String planCode = plan == null || plan.isBlank() ? null : plan.strip();
        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("status", st == null ? null : st.name());
        filters.put("plan", planCode);
        filters.put("cycle", cy == null ? null : cy.name());
        filters.put("report", rp == null ? null : rp.name());
        AccessListQuery query = AccessListQuery.of(PATH, q, filters, SORTS, "created", "desc", sort, dir, page, size);
        Page<SubscriptionManagementViews.Row> rows = null;
        SubscriptionManagementViews.Overview overview = null;
        List<SubscriptionManagementViews.Duplicate> duplicates = List.of();
        List<String> planCodes = List.of();
        try {
            overview = subscriptions.overview();
            rows = subscriptions.subscriptions(new SubscriptionManagementViews.Criteria(query.q(), st, planCode, cy, rp), query.pageable());
            duplicates = subscriptions.duplicates();
            planCodes = subscriptions.planCodes();
        } catch (DataAccessException ex) {
            log.error("Subscription directory could not be loaded", ex);
        }
        model.addAttribute("query", query);
        model.addAttribute("rows", rows);
        model.addAttribute("overview", overview);
        model.addAttribute("duplicates", duplicates);
        model.addAttribute("planCodes", planCodes);
        model.addAttribute("statuses", SubscriptionStatus.values());
        model.addAttribute("cycles", BillingCycle.values());
        model.addAttribute("reports", Report.values());
        model.addAttribute("pageSizes", AccessListQuery.SIZES);
        model.addAttribute("canManage", canManage(viewer));
        model.addAttribute("page", new WebPage("Platform", "School subscriptions",
                "Every school's subscriptions: their plan version, amounts, dates and status. Date reports never change a subscription.",
                NAV_KEY, List.of(new WebPage.Crumb("School subscriptions", null))));
        return "app/subscriptions/list";
    }

    // ============================== new subscription ==============================

    @GetMapping("/new")
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    public String newSubscription(@RequestParam(required = false) String school, @RequestParam(required = false) String plan,
                                  @RequestParam(required = false) String trial, @RequestParam(required = false) String autoRenew,
                                  @RequestParam(required = false) String discount, @RequestParam(required = false) String discountReason,
                                  @RequestParam(required = false) String review, Model model) {
        SubscribeForm form = new SubscribeForm(school == null ? null : school.strip(), plan, "true".equals(trial),
                review == null || "true".equals(autoRenew), discount, discountReason);
        SubscribeContext context = null;
        String schoolError = null;
        if (form.school() != null && !form.school().isBlank()) {
            context = subscriptions.subscribeContext(form.school()).orElse(null);
            if (context == null) {
                schoolError = "No school was found with that code.";
            }
        }
        String formError = null;
        Preview preview = null;
        if (context != null && review != null && context.blockedReason() == null) {
            Parsed parsed = parse(form);
            formError = parsed.error();
            if (formError == null) {
                try {
                    preview = subscriptions.preview(context.school().id(), parsed.command());
                } catch (BusinessException | ResourceNotFoundException ex) {
                    formError = safe(ex.getMessage());
                }
            }
        }
        model.addAttribute("form", form);
        model.addAttribute("context", context);
        model.addAttribute("schoolError", schoolError);
        model.addAttribute("formError", formError);
        model.addAttribute("preview", preview);
        model.addAttribute("mode", "new");
        model.addAttribute("page", page("New subscription",
                "Subscribe a school to a published plan. The price is calculated from the plan version and confirmed before saving.",
                crumb("New subscription", null)));
        return "app/subscriptions/form";
    }

    @PostMapping
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    public String create(@RequestParam(required = false) String schoolId, @RequestParam(required = false) String school,
                         @RequestParam(required = false) String plan, @RequestParam(required = false) String trial,
                         @RequestParam(required = false) String autoRenew, @RequestParam(required = false) String discount,
                         @RequestParam(required = false) String discountReason, RedirectAttributes redirect) {
        SubscribeForm form = new SubscribeForm(school, plan, "true".equals(trial), "true".equals(autoRenew), discount, discountReason);
        UUID sid = parseUuid(schoolId);
        Parsed parsed = parse(form);
        if (sid == null || parsed.error() != null) {
            redirect.addFlashAttribute("flashError", parsed.error() != null ? parsed.error() : "Choose the school first.");
            return "redirect:" + PATH + "/new" + (school == null ? "" : "?school=" + urlSafe(school));
        }
        UUID[] created = new UUID[1];
        String back = run(PATH + "/new?school=" + urlSafe(school), redirect, () -> {
            created[0] = subscriptions.create(sid, parsed.command());
            return "Subscription created.";
        });
        return created[0] == null ? back : "redirect:" + path(created[0]);
    }

    // ============================== subscription ==============================

    @GetMapping("/{id}")
    @PreAuthorize(SubscriptionManagementAccess.READ)
    public String subscription(@PathVariable String id, @AuthenticationPrincipal PlatformUserDetails viewer, Model model) {
        SubscriptionDetail d = load(id);
        model.addAttribute("d", d);
        model.addAttribute("canManage", canManage(viewer));
        model.addAttribute("today", LocalDate.now(ZONE));
        model.addAttribute("page", page(d.code(), (d.school().name() == null ? "" : d.school().name()) + " · "
                + d.planCode() + " v" + d.planVersion(), crumb(d.code(), null)));
        return "app/subscriptions/detail";
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    public String cancel(@PathVariable String id, @RequestParam(required = false) String version,
                         @RequestParam(required = false) String reason, RedirectAttributes redirect) {
        UUID sid = requireUuid(id);
        Long expected = parseLong(version);
        if (expected == null) {
            return outOfDate(sid, redirect);
        }
        return run(path(sid), redirect, () -> {
            subscriptions.cancel(sid, expected, reason);
            return "Subscription cancelled. Its terms and history are kept.";
        });
    }

    @PostMapping("/{id}/suspend")
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    public String suspend(@PathVariable String id, @RequestParam(required = false) String version,
                          @RequestParam(required = false) String reason, RedirectAttributes redirect) {
        UUID sid = requireUuid(id);
        Long expected = parseLong(version);
        if (expected == null) {
            return outOfDate(sid, redirect);
        }
        return run(path(sid), redirect, () -> {
            subscriptions.suspend(sid, expected, reason);
            return "Subscription suspended. The school has no plan features until it is reactivated.";
        });
    }

    @PostMapping("/{id}/reactivate")
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    public String reactivate(@PathVariable String id, @RequestParam(required = false) String version,
                             @RequestParam(required = false) String reason, RedirectAttributes redirect) {
        UUID sid = requireUuid(id);
        Long expected = parseLong(version);
        if (expected == null) {
            return outOfDate(sid, redirect);
        }
        return run(path(sid), redirect, () -> {
            subscriptions.reactivate(sid, expected, reason);
            return "Subscription reactivated. Its dates are unchanged.";
        });
    }

    @PostMapping("/{id}/renew")
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    public String renew(@PathVariable String id, @RequestParam(required = false) String version,
                        @RequestParam(required = false) String discount, @RequestParam(required = false) String discountReason,
                        RedirectAttributes redirect) {
        UUID sid = requireUuid(id);
        Long expected = parseLong(version);
        if (expected == null) {
            return outOfDate(sid, redirect);
        }
        BigDecimal amount;
        try {
            amount = parseMoney(discount);
        } catch (NumberFormatException ex) {
            redirect.addFlashAttribute("flashError", "Enter the discount as an amount, for example 500 or 500.50.");
            return "redirect:" + path(sid);
        }
        UUID[] created = new UUID[1];
        String back = run(path(sid), redirect, () -> {
            created[0] = subscriptions.renew(sid, expected, amount, discountReason);
            return "Renewed. The new period is a new subscription; the earlier one keeps its terms.";
        });
        return created[0] == null ? back : "redirect:" + path(created[0]);
    }

    // ============================== change plan ==============================

    @GetMapping("/{id}/change-plan")
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    public String changePlanForm(@PathVariable String id, @RequestParam(required = false) String plan,
                                 @RequestParam(required = false) String trial, @RequestParam(required = false) String autoRenew,
                                 @RequestParam(required = false) String discount, @RequestParam(required = false) String discountReason,
                                 @RequestParam(required = false) String reason, @RequestParam(required = false) String review,
                                 Model model, RedirectAttributes redirect) {
        SubscriptionDetail d = load(id);
        if (!d.canChangePlan()) {
            redirect.addFlashAttribute("flashError", d.duplicates()
                    ? "The school has several current subscriptions. Resolve them before changing the plan."
                    : "Only a current subscription can change plan.");
            return "redirect:" + path(d.id());
        }
        SubscribeForm form = new SubscribeForm(d.school().code(), plan, "true".equals(trial),
                review == null ? d.autoRenew() : "true".equals(autoRenew), discount, discountReason);
        SubscribeContext context = subscriptions.changePlanContext(d.id());
        String formError = null;
        Preview preview = null;
        if (review != null) {
            Parsed parsed = parse(form);
            formError = parsed.error();
            if (formError == null && parsed.command().planId() != null && parsed.command().planId().equals(d.planId())) {
                formError = "That is the current plan version. Choose a different plan.";
            }
            if (formError == null) {
                try {
                    preview = subscriptions.preview(d.school().id(), parsed.command());
                } catch (BusinessException | ResourceNotFoundException ex) {
                    formError = safe(ex.getMessage());
                }
            }
        }
        model.addAttribute("d", d);
        model.addAttribute("form", form);
        model.addAttribute("changeReason", reason);
        model.addAttribute("context", context);
        model.addAttribute("formError", formError);
        model.addAttribute("preview", preview);
        model.addAttribute("mode", "change");
        model.addAttribute("page", page("Change plan", d.code() + " · " + d.school().name(),
                crumb(d.code(), path(d.id())), crumb("Change plan", null)));
        return "app/subscriptions/form";
    }

    @PostMapping("/{id}/change-plan")
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    public String changePlan(@PathVariable String id, @RequestParam(required = false) String version,
                             @RequestParam(required = false) String plan, @RequestParam(required = false) String trial,
                             @RequestParam(required = false) String autoRenew, @RequestParam(required = false) String discount,
                             @RequestParam(required = false) String discountReason, @RequestParam(required = false) String reason,
                             RedirectAttributes redirect) {
        UUID sid = requireUuid(id);
        Long expected = parseLong(version);
        if (expected == null) {
            return outOfDate(sid, redirect);
        }
        Parsed parsed = parse(new SubscribeForm(null, plan, "true".equals(trial), "true".equals(autoRenew), discount, discountReason));
        if (parsed.error() != null) {
            redirect.addFlashAttribute("flashError", parsed.error());
            return "redirect:" + path(sid) + "/change-plan";
        }
        UUID[] created = new UUID[1];
        String back = run(path(sid), redirect, () -> {
            created[0] = subscriptions.changePlan(sid, expected, parsed.command(), reason);
            return "Plan changed. The earlier subscription is cancelled and kept; no proration or refund was made.";
        });
        return created[0] == null ? back : "redirect:" + path(created[0]);
    }

    // ============================== feature overrides ==============================

    @PostMapping("/{id}/overrides")
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    public String saveOverride(@PathVariable String id, @RequestParam(required = false) String featureCode,
                               @RequestParam(required = false) String enabled, @RequestParam(required = false) String usageLimit,
                               @RequestParam(required = false) String notes, RedirectAttributes redirect) {
        UUID sid = requireUuid(id);
        Integer limit;
        try {
            limit = usageLimit == null || usageLimit.isBlank() ? null : Integer.valueOf(usageLimit.strip());
        } catch (NumberFormatException ex) {
            redirect.addFlashAttribute("flashError", "Enter the usage limit as a whole number (leave it empty for unlimited).");
            return "redirect:" + path(sid) + "#overrides";
        }
        boolean on = !"false".equals(enabled);
        String back = run(path(sid), redirect, () -> {
            subscriptions.saveOverride(sid, featureCode, on, limit, notes);
            return "Feature override saved for the school.";
        });
        return back + "#overrides";
    }

    @PostMapping("/{id}/overrides/remove")
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    public String removeOverride(@PathVariable String id, @RequestParam(required = false) String featureCode,
                                 @RequestParam(required = false) String reason, RedirectAttributes redirect) {
        UUID sid = requireUuid(id);
        String back = run(path(sid), redirect, () -> {
            subscriptions.removeOverride(sid, featureCode, reason);
            return "Override removed. The feature follows the plan again.";
        });
        return back + "#overrides";
    }

    // ============================== helpers ==============================

    /** Values echoed back into the form (raw strings, never trusted). */
    public record SubscribeForm(String school, String plan, boolean trial, boolean autoRenew, String discount, String discountReason) {

        public boolean selected(Object planId) {
            return plan != null && planId != null && plan.equals(planId.toString());
        }
    }

    private record Parsed(SubscribeCommand command, String error) {
    }

    private static Parsed parse(SubscribeForm form) {
        UUID planId = parseUuid(form.plan());
        if (planId == null) {
            return new Parsed(null, "Choose a plan.");
        }
        BigDecimal discount;
        try {
            discount = parseMoney(form.discount());
        } catch (NumberFormatException ex) {
            return new Parsed(null, "Enter the discount as an amount, for example 500 or 500.50.");
        }
        return new Parsed(new SubscribeCommand(planId, form.trial(), form.autoRenew(), discount, form.discountReason()), null);
    }

    private static BigDecimal parseMoney(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return new BigDecimal(raw.strip().replace(",", ""));
    }

    private static boolean canManage(PlatformUserDetails viewer) {
        return viewer != null && viewer.hasPermission("SUBSCRIPTION_MANAGE");
    }

    private SubscriptionDetail load(String id) {
        UUID sid = parseUuid(id);
        if (sid == null) {
            throw new WebPageNotFoundException();
        }
        return subscriptions.subscription(sid).orElseThrow(WebPageNotFoundException::new);
    }

    private static UUID requireUuid(String id) {
        UUID sid = parseUuid(id);
        if (sid == null) {
            throw new WebPageNotFoundException();
        }
        return sid;
    }

    /** Runs a change and turns refusals into a message; programming errors still reach the error page. */
    private String run(String back, RedirectAttributes redirect, Supplier<String> action) {
        try {
            redirect.addFlashAttribute("flashSuccess", action.get());
        } catch (AccessDeniedException ex) {
            throw ex instanceof AuthorizationDeniedException ? ex : new AuthorizationDeniedException(safe(ex.getMessage()));
        } catch (InvalidStateTransitionException ex) {
            redirect.addFlashAttribute("flashError", "That change does not apply to this subscription's current status. The page shows its current state.");
        } catch (ResourceNotFoundException ex) {
            throw new WebPageNotFoundException();
        } catch (BusinessException | DuplicateResourceException ex) {
            redirect.addFlashAttribute("flashError", safe(ex.getMessage()));
        } catch (ConcurrencyFailureException ex) {
            log.info("Concurrent subscription change: {}", ex.getMessage());
            redirect.addFlashAttribute("flashError",
                    "This subscription changed after the page was opened, so nothing was saved. Check its current state and try again.");
        } catch (DataIntegrityViolationException ex) {
            log.warn("Subscription change refused by the database: {}", ex.getMostSpecificCause().getMessage());
            redirect.addFlashAttribute("flashError", "The change could not be saved. Reload the page and try again.");
        }
        return "redirect:" + back;
    }

    private static String outOfDate(UUID id, RedirectAttributes redirect) {
        redirect.addFlashAttribute("flashError", "The form is out of date, so nothing was changed. Check the current state and try again.");
        return "redirect:" + path(id);
    }

    private static String safe(String message) {
        return message == null || message.isBlank() || message.length() > 300 ? "The change could not be made." : message;
    }

    static String path(UUID id) {
        return PATH + "/" + id;
    }

    private static String urlSafe(String value) {
        return value == null ? "" : java.net.URLEncoder.encode(value.strip(), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static WebPage page(String title, String subtitle, WebPage.Crumb... crumbs) {
        List<WebPage.Crumb> all = new ArrayList<>();
        all.add(new WebPage.Crumb("School subscriptions", PATH));
        all.addAll(List.of(crumbs));
        return new WebPage("School subscriptions", title, subtitle, NAV_KEY, all);
    }

    private static WebPage.Crumb crumb(String label, String href) {
        return new WebPage.Crumb(label, href);
    }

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

    private static Long parseLong(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(value.strip());
        } catch (NumberFormatException invalid) {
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
