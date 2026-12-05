package com.vidya.web.app.school;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.master.school.dto.CompleteSchoolProfileResponse;
import com.vidya.master.school.dto.SchoolResponse;
import com.vidya.master.school.entity.SchoolBoard;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.school.service.SchoolDetailService;
import com.vidya.master.school.service.SchoolService;
import com.vidya.master.school.service.SchoolStatusPolicy;
import com.vidya.master.subscription.dto.SchoolSubscriptionResponse;
import com.vidya.master.subscription.dto.SubscriptionSummary;
import com.vidya.master.subscription.service.SchoolSubscriptionService;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.web.layout.WebPage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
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

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Platform School Management: the school list, the school detail page with its tabs, status changes
 * and document verification.
 *
 * <p>Authorization is on every handler ({@link SchoolWebAccess}): platform account + database
 * permission. Buttons are only shown to users who may use them, but hiding is a convenience: the
 * handlers and the services enforce the rules. Nothing about the user (id, role, scope) is read from
 * the request; the actor comes from the authenticated principal.
 */
@Slf4j
@Controller
@RequestMapping(SchoolPages.LIST_PATH)
@RequiredArgsConstructor
public class SchoolWebController {

    private final SchoolService schoolService;
    private final SchoolDetailService detailService;
    private final SchoolSubscriptionService subscriptionService;
    private final SchoolPages pages;
    private final SchoolViewHelper viewHelper;

    @ModelAttribute("vh")
    public SchoolViewHelper viewHelper() {
        return viewHelper;
    }

    // ============================== List ==============================

    @GetMapping
    @PreAuthorize(SchoolWebAccess.READ)
    public String list(@RequestParam(required = false) String q,
                       @RequestParam(required = false) String status,
                       @RequestParam(required = false) String board,
                       @RequestParam(required = false) String sort,
                       @RequestParam(required = false) String dir,
                       @RequestParam(required = false) Integer page,
                       @RequestParam(required = false) Integer size,
                       @AuthenticationPrincipal PlatformUserDetails viewer,
                       Model model) {
        SchoolListQuery query = SchoolListQuery.parse(q, status, board, sort, dir, page, size);
        Page<SchoolResponse> schools = schoolService.getAllSchools(
                query.pageable(), query.status(), query.board(), query.q());

        boolean showSubscriptions = viewer.hasPermission("SUBSCRIPTION_READ");
        Map<UUID, SubscriptionSummary> subscriptions = showSubscriptions && schools.hasContent()
                ? subscriptionService.getCurrentSubscriptions(schools.getContent().stream().map(SchoolResponse::id).toList())
                : Map.of();

        Map<SchoolStatus, Long> counts = schoolService.countSchoolsByStatus();

        model.addAttribute("query", query);
        model.addAttribute("schools", schools);
        model.addAttribute("rows", schools.getContent().stream()
                .map(s -> new SchoolRow(s, subscriptions.get(s.id()))).toList());
        model.addAttribute("showSubscriptions", showSubscriptions);
        model.addAttribute("kpis", statusKpis(counts, query));
        model.addAttribute("statuses", SchoolStatus.values());
        model.addAttribute("boards", SchoolBoard.values());
        model.addAttribute("pageSizes", List.of(10, 20, 50));
        model.addAttribute("page", new WebPage("School management", "Schools",
                "Every school registered on Vidya. New schools join through onboarding.",
                SchoolPages.NAV_KEY, List.of(new WebPage.Crumb("Schools", null))));
        return "app/schools/list";
    }

    /** One list row: the school and, when the viewer may see subscriptions, its current subscription. */
    public record SchoolRow(SchoolResponse school, SubscriptionSummary subscription) {
    }

    /** One KPI card, linking to the list filtered by its status (or to the unfiltered list). */
    public record Kpi(String key, String label, long value, String icon, String tone, String hint, String href,
                      boolean selected) {
    }

    /** How one status is shown as a KPI card. */
    private record StatusCard(SchoolStatus status, String label, String icon, String tone, String hint) {
    }

    /**
     * One card per {@link SchoolStatus}, in display order. <b>Total</b> counts every school record in
     * every status (active, suspended, deactivated, archived and the onboarding statuses draft, pending
     * and verified); since each status has exactly one card, the status cards always add up to Total.
     */
    private static final List<StatusCard> STATUS_CARDS = List.of(
            new StatusCard(SchoolStatus.ACTIVE, "Active", "building", "success", "Using Vidya"),
            new StatusCard(SchoolStatus.SUSPENDED, "Suspended", "lock", "warning", "Access blocked"),
            new StatusCard(SchoolStatus.DEACTIVATED, "Deactivated", "alert", "danger", "Access closed"),
            new StatusCard(SchoolStatus.ARCHIVED, "Archived", "package", "neutral", "Kept for records"),
            new StatusCard(SchoolStatus.DRAFT, "Draft", "clipboard", "neutral", "Onboarding"),
            new StatusCard(SchoolStatus.PENDING, "Pending", "flow", "primary", "Onboarding"),
            new StatusCard(SchoolStatus.VERIFIED, "Verified", "shield", "primary", "Onboarding"));

    static {
        // A status added later without a card would silently drop out of the cards: refuse to start.
        Set<SchoolStatus> covered = java.util.EnumSet.noneOf(SchoolStatus.class);
        STATUS_CARDS.forEach(c -> covered.add(c.status()));
        if (covered.size() != STATUS_CARDS.size() || !covered.containsAll(Set.of(SchoolStatus.values()))) {
            throw new IllegalStateException("Every SchoolStatus needs exactly one KPI card");
        }
    }

    /** The Total card followed by one card per status. */
    static List<Kpi> statusKpis(Map<SchoolStatus, Long> counts, SchoolListQuery query) {
        long total = 0;
        for (SchoolStatus status : SchoolStatus.values()) {
            total += counts.getOrDefault(status, 0L);
        }
        List<Kpi> kpis = new java.util.ArrayList<>();
        kpis.add(kpi("total", "Total schools", total, "building", "primary", "All statuses", null, query));
        for (StatusCard card : STATUS_CARDS) {
            kpis.add(kpi(card.status().name().toLowerCase(java.util.Locale.ROOT), card.label(),
                    counts.getOrDefault(card.status(), 0L), card.icon(), card.tone(), card.hint(), card.status(), query));
        }
        return List.copyOf(kpis);
    }

    private static Kpi kpi(String key, String label, long value, String icon, String tone, String hint,
                           SchoolStatus filter, SchoolListQuery query) {
        String href = filter == null ? SchoolPages.LIST_PATH : SchoolPages.LIST_PATH + "?status=" + filter.name();
        boolean selected = filter == null ? !query.filtered() : filter == query.status() && query.q() == null && query.board() == null;
        return new Kpi(key, label, value, icon, tone, hint, href, selected);
    }

    // ============================== Detail ==============================

    @GetMapping("/{code}")
    @PreAuthorize(SchoolWebAccess.READ)
    public String detail(@PathVariable String code,
                         @RequestParam(required = false) String tab,
                         @AuthenticationPrincipal PlatformUserDetails viewer,
                         Model model) {
        SchoolResponse school = pages.load(code);
        CompleteSchoolProfileResponse profile = detailService.getCompleteSchoolProfile(school.id());
        String activeTab = SchoolPages.tab(tab);

        boolean canSeeSubscription = viewer.hasPermission("SUBSCRIPTION_READ");
        if ("subscription".equals(activeTab) && !canSeeSubscription) {
            activeTab = "overview";
        }
        Permissions can = new Permissions(
                viewer.hasPermission("SCHOOL_UPDATE"),
                viewer.hasPermission("SCHOOL_UPDATE") && viewer.hasPermission("TENANT_SUSPEND"),
                viewer.hasPermission("ONBOARDING_VERIFY"),
                canSeeSubscription);

        model.addAttribute("school", profile.school());
        model.addAttribute("profile", profile);
        model.addAttribute("tab", activeTab);
        model.addAttribute("tabs", SchoolPages.TABS.stream()
                .filter(t -> can.subscription() || !"subscription".equals(t))
                .map(t -> new Tab(t, viewHelper.label(t), SchoolPages.detailPath(profile.school(), t)))
                .toList());
        model.addAttribute("can", can);
        model.addAttribute("tenant", schoolService.findTenantSummary(school.id()).orElse(null));
        model.addAttribute("statusTargets", can.status()
                ? List.copyOf(SchoolStatusPolicy.allowedTargets(profile.school().status())) : List.of());
        model.addAttribute("branchCodes", profile.branches().stream()
                .collect(java.util.stream.Collectors.toMap(b -> b.id(), b -> b.branchCode(), (a, b) -> a)));

        if (can.subscription()) {
            Map<UUID, SubscriptionSummary> current = subscriptionService.getCurrentSubscriptions(Set.of(school.id()));
            model.addAttribute("currentSubscription", current.get(school.id()));
            if ("subscription".equals(activeTab)) {
                Page<SchoolSubscriptionResponse> history = subscriptionService.getSubscriptionHistory(
                        school.id(), PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "createdAt")));
                model.addAttribute("subscriptionHistory", history.getContent());
            }
        }

        model.addAttribute("page", SchoolPages.page(profile.school(), profile.school().schoolName(),
                profile.school().schoolCode(), null));
        return "app/schools/detail";
    }

    /** One tab link of the detail page. */
    public record Tab(String key, String label, String href) {
    }

    /** What the viewer may do on the detail page (display only; every action is authorized again). */
    public record Permissions(boolean edit, boolean status, boolean verify, boolean subscription) {
    }

    // ============================== Status ==============================

    @PostMapping("/{code}/status")
    @PreAuthorize(SchoolWebAccess.STATUS)
    public String changeStatus(@PathVariable String code,
                               @RequestParam(required = false) String status,
                               @RequestParam(required = false) String reason,
                               RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        SchoolStatus target = parseStatus(status);
        String cleanReason = reason == null ? null : reason.strip();
        if (target == null || !SchoolStatusPolicy.isAllowed(school.status(), target)) {
            redirect.addFlashAttribute("flashError", "That status change is not allowed for a school that is "
                    + viewHelper.label(school.status()).toLowerCase() + ".");
            return SchoolPages.redirectTo(school, null);
        }
        if (cleanReason != null && cleanReason.length() > 500) {
            redirect.addFlashAttribute("flashError", "The reason must not exceed 500 characters.");
            return SchoolPages.redirectTo(school, null);
        }
        if ((target == SchoolStatus.SUSPENDED || target == SchoolStatus.DEACTIVATED)
                && (cleanReason == null || cleanReason.isEmpty())) {
            redirect.addFlashAttribute("flashError", "Please give a reason for this change.");
            return SchoolPages.redirectTo(school, null);
        }
        try {
            schoolService.changeSchoolStatus(school.id(), target, cleanReason);
            redirect.addFlashAttribute("flashSuccess", "School status changed to "
                    + viewHelper.label(target).toLowerCase() + ".");
        } catch (InvalidStateTransitionException | BusinessException | DuplicateResourceException ex) {
            redirect.addFlashAttribute("flashError", SchoolPages.messageFor(ex));
        }
        return SchoolPages.redirectTo(school, null);
    }

    private static SchoolStatus parseStatus(String value) {
        if (value == null) {
            return null;
        }
        try {
            return SchoolStatus.valueOf(value.trim());
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    // ============================== Documents ==============================

    @PostMapping("/{code}/documents/{documentId}/verify")
    @PreAuthorize(SchoolWebAccess.VERIFY)
    public String verifyDocument(@PathVariable String code,
                                 @PathVariable UUID documentId,
                                 @AuthenticationPrincipal PlatformUserDetails viewer,
                                 RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        try {
            detailService.verifyDocument(school.id(), documentId, viewer.getUserId());
            redirect.addFlashAttribute("flashSuccess", "Document verified.");
        } catch (ResourceNotFoundException ex) {
            redirect.addFlashAttribute("flashError", "That document was not found for this school.");
        } catch (InvalidStateTransitionException | BusinessException ex) {
            redirect.addFlashAttribute("flashError", SchoolPages.messageFor(ex));
        }
        return SchoolPages.redirectTo(school, "documents");
    }

    @PostMapping("/{code}/documents/{documentId}/reject")
    @PreAuthorize(SchoolWebAccess.VERIFY)
    public String rejectDocument(@PathVariable String code,
                                 @PathVariable UUID documentId,
                                 @RequestParam(required = false) String reason,
                                 @AuthenticationPrincipal PlatformUserDetails viewer,
                                 RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        try {
            detailService.rejectDocument(school.id(), documentId, viewer.getUserId(), reason);
            redirect.addFlashAttribute("flashSuccess", "Document rejected.");
        } catch (ResourceNotFoundException ex) {
            redirect.addFlashAttribute("flashError", "That document was not found for this school.");
        } catch (InvalidStateTransitionException | BusinessException ex) {
            redirect.addFlashAttribute("flashError", SchoolPages.messageFor(ex));
        }
        return SchoolPages.redirectTo(school, "documents");
    }
}
