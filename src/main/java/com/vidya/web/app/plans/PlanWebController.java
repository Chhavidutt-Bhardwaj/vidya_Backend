package com.vidya.web.app.plans;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.PlanTier;
import com.vidya.master.subscription.management.PlanManagementAccess;
import com.vidya.master.subscription.management.PlanManagementViews;
import com.vidya.master.subscription.management.PlanManagementViews.CustomPlanContext;
import com.vidya.master.subscription.management.PlanManagementViews.EntitlementCommand;
import com.vidya.master.subscription.management.PlanManagementViews.PlanDetail;
import com.vidya.master.subscription.management.PlanManagementViews.PlanTerms;
import com.vidya.master.subscription.management.PlatformPlanManagementService;
import com.vidya.web.app.access.AccessListQuery;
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
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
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
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Subscription Plan Management pages ({@code /app/plans}): directory, plan versions, new plans, draft editing,
 * publishing, deprecation, new versions, custom school plans and comparison.
 *
 * <p>Every handler is authorized ({@link PlanManagementAccess}: {@code SUBSCRIPTION_MANAGE} + platform account)
 * and the service authorizes again and applies every rule. Plans are addressed by id and loaded on the server;
 * status, version numbers, prices and entitlements are never taken from the browser as facts, only as the
 * requested terms that the service validates. Every form posts with CSRF protection.
 */
@Slf4j
@Controller
@RequestMapping(PlanWebController.PATH)
@RequiredArgsConstructor
public class PlanWebController {

    public static final String PATH = "/app/plans";
    public static final String NAV_KEY = "subscriptions";

    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    private static final Map<String, List<String>> SORTS = Map.of(
            "code", List.of("planCode", "version"), "name", List.of("name", "planCode", "version"),
            "price", List.of("basePrice", "planCode", "version"), "status", List.of("status", "planCode", "version"),
            "updated", List.of("updatedAt", "planCode", "version"));

    private final PlatformPlanManagementService plans;
    private final SchoolViewHelper viewHelper;
    private final PlanViewHelper planViewHelper;

    @ModelAttribute("vh")
    public SchoolViewHelper vh() {
        return viewHelper;
    }

    @ModelAttribute("pv")
    public PlanViewHelper pv() {
        return planViewHelper;
    }

    // ============================== directory ==============================

    @GetMapping
    @PreAuthorize(PlanManagementAccess.MANAGE)
    public String list(@RequestParam(required = false) String q, @RequestParam(required = false) String status,
                       @RequestParam(required = false) String cycle, @RequestParam(required = false) String tier,
                       @RequestParam(required = false) String kind, @RequestParam(required = false) String sort,
                       @RequestParam(required = false) String dir, @RequestParam(required = false) Integer page,
                       @RequestParam(required = false) Integer size, Model model) {
        PlanStatus st = parseEnum(PlanStatus.class, status);
        BillingCycle cy = parseEnum(BillingCycle.class, cycle);
        PlanTier ti = parseEnum(PlanTier.class, tier);
        Boolean custom = "CUSTOM".equalsIgnoreCase(kind) ? Boolean.TRUE : "STANDARD".equalsIgnoreCase(kind) ? Boolean.FALSE : null;
        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("status", st == null ? null : st.name());
        filters.put("cycle", cy == null ? null : cy.name());
        filters.put("tier", ti == null ? null : ti.name());
        filters.put("kind", custom == null ? null : (custom ? "CUSTOM" : "STANDARD"));
        AccessListQuery query = AccessListQuery.of(PATH, q, filters, SORTS, "code", "asc", sort, dir, page, size);
        Page<PlanManagementViews.PlanRow> rows = null;
        PlanManagementViews.Overview overview = null;
        try {
            overview = plans.overview();
            rows = plans.plans(new PlanManagementViews.Criteria(query.q(), st, cy, ti, custom), query.pageable());
        } catch (DataAccessException ex) {
            log.error("Plan directory could not be loaded", ex);
        }
        model.addAttribute("query", query);
        model.addAttribute("rows", rows);
        model.addAttribute("overview", overview);
        model.addAttribute("statuses", PlanStatus.values());
        model.addAttribute("cycles", BillingCycle.values());
        model.addAttribute("tiers", PlanTier.values());
        model.addAttribute("pageSizes", AccessListQuery.SIZES);
        model.addAttribute("maxCompare", PlanManagementViews.MAX_COMPARE);
        model.addAttribute("page", new WebPage("Platform", "Subscription plans",
                "Plan versions, their prices and entitlements. Published versions never change; new terms get a new version.",
                NAV_KEY, List.of(new WebPage.Crumb("Subscription plans", null))));
        return "app/plans/list";
    }

    // ============================== new standard plan ==============================

    @GetMapping("/new")
    @PreAuthorize(PlanManagementAccess.MANAGE)
    public String newPlan(Model model) {
        return form(model, "new", PlanForm.blank(PlanManagementViews.DEFAULT_CURRENCY), null, null, null);
    }

    @PostMapping
    @PreAuthorize(PlanManagementAccess.MANAGE)
    public String create(@RequestParam MultiValueMap<String, String> params, Model model, RedirectAttributes redirect) {
        PlanForm form = PlanForm.of(params);
        Parsed parsed = parse(params, null);
        if (parsed.error() != null) {
            return form(model, "new", form, null, null, parsed.error());
        }
        try {
            UUID id = plans.createPlan(form.code(), parsed.terms());
            redirect.addFlashAttribute("flashSuccess", "Draft created. Review it, then publish it when it is ready.");
            return "redirect:" + planPath(id);
        } catch (DuplicateResourceException | BusinessException ex) {
            return form(model, "new", form, null, null, safe(ex.getMessage()));
        } catch (AccessDeniedException ex) {
            throw rethrow(ex);
        } catch (DataIntegrityViolationException ex) {
            return form(model, "new", form, null, null, "The plan could not be saved. The code may have just been taken.");
        }
    }

    // ============================== custom plan ==============================

    @GetMapping("/custom/new")
    @PreAuthorize(PlanManagementAccess.MANAGE)
    public String newCustomPlan(@RequestParam(required = false) String school, Model model) {
        PlanForm form = PlanForm.blank(PlanManagementViews.DEFAULT_CURRENCY);
        CustomPlanContext context = null;
        String schoolError = null;
        if (school != null && !school.isBlank()) {
            context = plans.customPlanContext(school).orElse(null);
            if (context == null) {
                schoolError = "No school was found with that code.";
            }
        }
        model.addAttribute("schoolQuery", school == null ? null : school.strip());
        model.addAttribute("schoolError", schoolError);
        return form(model, "custom", form, null, context, null);
    }

    @PostMapping("/custom")
    @PreAuthorize(PlanManagementAccess.MANAGE)
    public String createCustom(@RequestParam MultiValueMap<String, String> params, Model model, RedirectAttributes redirect) {
        PlanForm form = PlanForm.of(params);
        String schoolCode = params.getFirst("schoolCode");
        CustomPlanContext context = schoolCode == null ? null : plans.customPlanContext(schoolCode).orElse(null);
        model.addAttribute("schoolQuery", schoolCode);
        if (context == null) {
            model.addAttribute("schoolError", "Find the school first.");
            return form(model, "custom", form, null, null, "Choose the school this custom plan is for.");
        }
        UUID schoolId = parseUuid(params.getFirst("schoolId"));
        if (schoolId == null || !schoolId.equals(context.school().id())) {
            return form(model, "custom", form, null, context, "The school changed. Check it and try again.");
        }
        Parsed parsed = parse(params, PlanTier.CUSTOM);
        if (parsed.error() != null) {
            return form(model, "custom", form, null, context, parsed.error());
        }
        boolean deprecateOlder = "true".equals(params.getFirst("deprecateOlder"));
        try {
            UUID id = plans.createCustomPlan(schoolId, parsed.terms(), deprecateOlder);
            redirect.addFlashAttribute("flashSuccess", "Custom plan published for " + context.school().name() + ".");
            return "redirect:" + planPath(id);
        } catch (BusinessException ex) {
            return form(model, "custom", form, null, context, safe(ex.getMessage()));
        } catch (AccessDeniedException ex) {
            throw rethrow(ex);
        } catch (DataIntegrityViolationException | ConcurrencyFailureException ex) {
            log.info("Custom plan creation refused by the database: {}", ex.getMessage());
            return form(model, "custom", form, null, context,
                    "The custom plan could not be saved because the school's plans changed at the same time. Try again.");
        }
    }

    // ============================== comparison ==============================

    @GetMapping("/compare")
    @PreAuthorize(PlanManagementAccess.MANAGE)
    public String compare(@RequestParam(name = "ids", required = false) List<String> ids, Model model, RedirectAttributes redirect) {
        List<UUID> parsed = new ArrayList<>();
        if (ids != null) {
            for (String id : ids) {
                UUID u = parseUuid(id);
                if (u != null && !parsed.contains(u)) {
                    parsed.add(u);
                }
            }
        }
        if (parsed.size() < 2 || parsed.size() > PlanManagementViews.MAX_COMPARE) {
            redirect.addFlashAttribute("flashError", "Choose two to " + PlanManagementViews.MAX_COMPARE
                    + " plan versions to compare.");
            return "redirect:" + PATH;
        }
        try {
            model.addAttribute("cmp", plans.compare(parsed));
        } catch (BusinessException | ResourceNotFoundException ex) {
            redirect.addFlashAttribute("flashError", "Those plan versions could not be compared. Choose them again.");
            return "redirect:" + PATH;
        }
        model.addAttribute("page", page("Compare plans", "Terms and entitlements side by side. Rows that differ are highlighted.",
                crumb("Compare", null)));
        return "app/plans/compare";
    }

    // ============================== plan version ==============================

    @GetMapping("/{id}")
    @PreAuthorize(PlanManagementAccess.MANAGE)
    public String plan(@PathVariable String id, Model model) {
        PlanDetail p = load(id);
        model.addAttribute("p", p);
        model.addAttribute("today", LocalDate.now(ZONE));
        model.addAttribute("page", page(p.name(), p.code() + " · version " + p.version(), crumb(label(p), null)));
        return "app/plans/plan";
    }

    @GetMapping("/{id}/edit")
    @PreAuthorize(PlanManagementAccess.MANAGE)
    public String edit(@PathVariable String id, Model model, RedirectAttributes redirect) {
        PlanDetail p = load(id);
        if (!p.editable()) {
            redirect.addFlashAttribute("flashError", p.editRestriction());
            return "redirect:" + planPath(p.id());
        }
        return form(model, "edit", PlanForm.of(p), p, null, null);
    }

    @PostMapping("/{id}")
    @PreAuthorize(PlanManagementAccess.MANAGE)
    public String update(@PathVariable String id, @RequestParam MultiValueMap<String, String> params, Model model,
                         RedirectAttributes redirect) {
        PlanDetail p = load(id);
        PlanForm form = PlanForm.of(params);
        Long version = parseLong(params.getFirst("version"));
        if (version == null) {
            return form(model, "edit", form, p, null, "The form is out of date. Reload the page and try again.");
        }
        Parsed parsed = parse(params, null);
        if (parsed.error() != null) {
            return form(model, "edit", form, p, null, parsed.error());
        }
        try {
            plans.updateDraft(p.id(), version, parsed.terms());
            redirect.addFlashAttribute("flashSuccess", "Draft saved.");
            return "redirect:" + planPath(p.id());
        } catch (BusinessException ex) {
            if (!p.editable()) {
                redirect.addFlashAttribute("flashError", safe(ex.getMessage()));
                return "redirect:" + planPath(p.id());
            }
            return form(model, "edit", form, p, null, safe(ex.getMessage()));
        } catch (AccessDeniedException ex) {
            throw rethrow(ex);
        } catch (ConcurrencyFailureException ex) {
            redirect.addFlashAttribute("flashError",
                    "Someone else changed this draft at the same time, so nothing was saved. Check the current terms and try again.");
            return "redirect:" + planPath(p.id());
        } catch (DataIntegrityViolationException ex) {
            log.warn("Draft plan change refused by the database: {}", ex.getMostSpecificCause().getMessage());
            redirect.addFlashAttribute("flashError", "The draft could not be saved. Reload the page and try again.");
            return "redirect:" + planPath(p.id());
        }
    }

    @PostMapping("/{id}/publish")
    @PreAuthorize(PlanManagementAccess.MANAGE)
    public String publish(@PathVariable String id, @RequestParam(required = false) String version,
                          @RequestParam(required = false) String deprecateOlder, RedirectAttributes redirect) {
        UUID planId = requireUuid(id);
        Long expected = parseLong(version);
        if (expected == null) {
            return outOfDate(planId, redirect);
        }
        return run(planPath(planId), redirect, () -> plans.publish(planId, expected, "true".equals(deprecateOlder)));
    }

    @PostMapping("/{id}/deprecate")
    @PreAuthorize(PlanManagementAccess.MANAGE)
    public String deprecate(@PathVariable String id, @RequestParam(required = false) String version, RedirectAttributes redirect) {
        UUID planId = requireUuid(id);
        Long expected = parseLong(version);
        if (expected == null) {
            return outOfDate(planId, redirect);
        }
        return run(planPath(planId), redirect, () -> {
            plans.deprecate(planId, expected);
            return "Plan version deprecated. It is no longer offered; schools already on it keep it unchanged.";
        });
    }

    @PostMapping("/{id}/new-version")
    @PreAuthorize(PlanManagementAccess.MANAGE)
    public String newVersion(@PathVariable String id, RedirectAttributes redirect) {
        UUID planId = requireUuid(id);
        UUID[] created = new UUID[1];
        String back = run(planPath(planId), redirect, () -> {
            created[0] = plans.createVersion(planId);
            return "New draft version created with the same terms. Change what you need, then publish it.";
        });
        return created[0] == null ? back : "redirect:" + planPath(created[0]) + "/edit";
    }

    // ============================== helpers ==============================

    private String form(Model model, String mode, PlanForm form, PlanDetail plan, CustomPlanContext context, String error) {
        model.addAttribute("mode", mode);
        model.addAttribute("form", form);
        model.addAttribute("p", plan);
        model.addAttribute("context", context);
        model.addAttribute("formError", error);
        model.addAttribute("catalog", plans.featureCatalog());
        model.addAttribute("cycles", BillingCycle.values());
        model.addAttribute("tiers", PlanTier.values());
        model.addAttribute("currencies", PlanManagementViews.SUPPORTED_CURRENCIES.stream().sorted().toList());
        model.addAttribute("today", LocalDate.now(ZONE));
        WebPage page = switch (mode) {
            case "edit" -> page("Edit draft", plan.code() + " · version " + plan.version(),
                    crumb(label(plan), planPath(plan.id())), crumb("Edit draft", null));
            case "custom" -> page("New custom plan",
                    "A plan for one school. It is published as soon as it is created.", crumb("New custom plan", null));
            default -> page("New plan", "Creates version 1 as a draft. Publish it when the terms are final.",
                    crumb("New plan", null));
        };
        model.addAttribute("page", page);
        return "app/plans/form";
    }

    /** Requested terms from the form; values the service still validates. */
    private record Parsed(PlanTerms terms, String error) {
    }

    private static Parsed parse(MultiValueMap<String, String> p, PlanTier forcedTier) {
        BigDecimal price = null;
        String rawPrice = p.getFirst("price");
        if (rawPrice != null && !rawPrice.isBlank()) {
            try {
                price = new BigDecimal(rawPrice.strip().replace(",", ""));
            } catch (NumberFormatException ex) {
                return new Parsed(null, "Enter the price as a number, for example 4999 or 4999.50.");
            }
        }
        Integer trialDays = 0;
        String rawTrial = p.getFirst("trialDays");
        if (rawTrial != null && !rawTrial.isBlank()) {
            try {
                trialDays = Integer.valueOf(rawTrial.strip());
            } catch (NumberFormatException ex) {
                return new Parsed(null, "Enter the trial days as a whole number.");
            }
        }
        LocalDate effectiveFrom = null;
        String rawDate = p.getFirst("effectiveFrom");
        if (rawDate != null && !rawDate.isBlank()) {
            try {
                effectiveFrom = LocalDate.parse(rawDate.strip());
            } catch (DateTimeParseException ex) {
                return new Parsed(null, "Enter the effective date as a date.");
            }
        }
        List<EntitlementCommand> entitlements = new ArrayList<>();
        List<String> features = p.get("feature");
        if (features != null) {
            for (String raw : new LinkedHashSet<>(features)) {
                UUID featureId = parseUuid(raw);
                if (featureId == null) {
                    return new Parsed(null, "A selected feature is not valid. Reload the page and try again.");
                }
                Integer limit = null;
                String rawLimit = p.getFirst("limit_" + featureId);
                if (rawLimit != null && !rawLimit.isBlank()) {
                    try {
                        limit = Integer.valueOf(rawLimit.strip());
                    } catch (NumberFormatException ex) {
                        return new Parsed(null, "Enter usage limits as whole numbers (leave empty for unlimited).");
                    }
                }
                entitlements.add(new EntitlementCommand(featureId, limit));
            }
        }
        PlanTier tier = forcedTier != null ? forcedTier : parseEnum(PlanTier.class, p.getFirst("tier"));
        return new Parsed(new PlanTerms(p.getFirst("name"), p.getFirst("description"),
                parseEnum(BillingCycle.class, p.getFirst("cycle")), price, p.getFirst("currency"), trialDays, tier,
                forcedTier != null ? null : effectiveFrom, entitlements), null);
    }

    /** Values echoed back into the plan form (raw strings, never trusted). */
    public record PlanForm(String code, String name, String description, String cycle, String price, String currency,
                           String trialDays, String tier, String effectiveFrom, Set<String> features,
                           Map<String, String> limits, boolean deprecateOlder) {

        static PlanForm blank(String currency) {
            return new PlanForm(null, null, null, null, null, currency, "0", null, null, Set.of(), Map.of(), true);
        }

        static PlanForm of(MultiValueMap<String, String> p) {
            Set<String> features = new LinkedHashSet<>(p.getOrDefault("feature", List.of()));
            Map<String, String> limits = new LinkedHashMap<>();
            p.forEach((k, v) -> {
                if (k.startsWith("limit_") && v != null && !v.isEmpty() && v.get(0) != null) {
                    limits.put(k.substring(6), v.get(0));
                }
            });
            return new PlanForm(p.getFirst("code"), p.getFirst("name"), p.getFirst("description"), p.getFirst("cycle"),
                    p.getFirst("price"), p.getFirst("currency"), p.getFirst("trialDays"), p.getFirst("tier"),
                    p.getFirst("effectiveFrom"), features, limits, "true".equals(p.getFirst("deprecateOlder")));
        }

        static PlanForm of(PlanDetail d) {
            Set<String> features = new LinkedHashSet<>();
            Map<String, String> limits = new LinkedHashMap<>();
            d.modules().forEach(m -> m.items().forEach(e -> {
                if (e.included()) {
                    features.add(e.featureId().toString());
                    if (e.usageLimit() != null) {
                        limits.put(e.featureId().toString(), String.valueOf(e.usageLimit()));
                    }
                }
            }));
            return new PlanForm(d.code(), d.name(), d.description(), d.cycle().name(), d.price().toPlainString(),
                    d.currency(), String.valueOf(d.trialDays()), d.tier().name(),
                    d.effectiveFrom() == null ? null : d.effectiveFrom().toString(), features, limits, true);
        }

        public boolean has(Object featureId) {
            return featureId != null && features.contains(featureId.toString());
        }

        public String limit(Object featureId) {
            return featureId == null ? null : limits.get(featureId.toString());
        }
    }

    private PlanDetail load(String id) {
        UUID planId = parseUuid(id);
        if (planId == null) {
            throw new WebPageNotFoundException();
        }
        return plans.plan(planId).orElseThrow(WebPageNotFoundException::new);
    }

    private static UUID requireUuid(String id) {
        UUID planId = parseUuid(id);
        if (planId == null) {
            throw new WebPageNotFoundException();
        }
        return planId;
    }

    /** Runs a change and turns refusals into a message; programming errors still reach the error page. */
    private String run(String back, RedirectAttributes redirect, Supplier<String> action) {
        try {
            redirect.addFlashAttribute("flashSuccess", action.get());
        } catch (AccessDeniedException ex) {
            throw rethrow(ex);
        } catch (InvalidStateTransitionException ex) {
            redirect.addFlashAttribute("flashError", "That change no longer applies to this version. The page shows its current status.");
        } catch (ResourceNotFoundException ex) {
            throw new WebPageNotFoundException();
        } catch (BusinessException | DuplicateResourceException ex) {
            redirect.addFlashAttribute("flashError", safe(ex.getMessage()));
        } catch (ConcurrencyFailureException ex) {
            log.info("Concurrent plan change: {}", ex.getMessage());
            redirect.addFlashAttribute("flashError",
                    "Someone else changed this plan at the same time, so nothing was saved. Check the current state and try again.");
        } catch (DataIntegrityViolationException ex) {
            log.warn("Plan change refused by the database: {}", ex.getMostSpecificCause().getMessage());
            redirect.addFlashAttribute("flashError", "The change could not be saved. Reload the page and try again.");
        }
        return "redirect:" + back;
    }

    private static String outOfDate(UUID planId, RedirectAttributes redirect) {
        redirect.addFlashAttribute("flashError", "The form is out of date, so nothing was changed. Check the current state and try again.");
        return "redirect:" + planPath(planId);
    }

    private static RuntimeException rethrow(AccessDeniedException ex) {
        return ex instanceof AuthorizationDeniedException ? ex : new AuthorizationDeniedException(safe(ex.getMessage()));
    }

    private static String safe(String message) {
        return message == null || message.isBlank() || message.length() > 300 ? "The change could not be made." : message;
    }

    static String planPath(UUID id) {
        return PATH + "/" + id;
    }

    private static String label(PlanDetail p) {
        return p.code() + " v" + p.version();
    }

    private static WebPage page(String title, String subtitle, WebPage.Crumb... crumbs) {
        List<WebPage.Crumb> all = new ArrayList<>();
        all.add(new WebPage.Crumb("Subscription plans", PATH));
        all.addAll(List.of(crumbs));
        return new WebPage("Subscription plans", title, subtitle, NAV_KEY, all);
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
