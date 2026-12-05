package com.vidya.web.app.onboarding;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.common.exception.TenantProvisioningException;
import com.vidya.master.onboarding.dto.RejectOnboardingRequest;
import com.vidya.master.onboarding.dto.VerifyOnboardingRequest;
import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.onboarding.management.OnboardingAction;
import com.vidya.master.onboarding.management.OnboardingManagementService;
import com.vidya.master.onboarding.management.OnboardingStage;
import com.vidya.master.onboarding.management.OnboardingViews;
import com.vidya.master.onboarding.service.OnboardingService;
import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.school.service.SchoolDetailService;
import com.vidya.master.workflow.admin.dto.InitialSchoolAdminRequest;
import com.vidya.master.workflow.admin.dto.InitialSchoolAdminResponse;
import com.vidya.master.workflow.dto.PaymentWaiverRequest;
import com.vidya.master.workflow.dto.PlanSelectionRequest;
import com.vidya.master.workflow.dto.WorkflowActivationResponse;
import com.vidya.master.workflow.dto.WorkflowApproveRequest;
import com.vidya.master.workflow.dto.WorkflowProvisionResponse;
import com.vidya.master.workflow.service.SchoolOnboardingWorkflowService;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.web.app.school.SchoolViewHelper;
import com.vidya.web.error.WebPageNotFoundException;
import com.vidya.web.layout.WebPage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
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
import org.springframework.web.util.UriComponentsBuilder;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Platform Onboarding Management: overview and application list ({@code /app/onboarding}), the application
 * detail page ({@code /app/onboarding/{code}}) and every workflow action.
 *
 * <p>Authorization is on every handler ({@link OnboardingWebAccess}: platform account + database
 * permission) and again in the services. Buttons are shown only for actions that apply and that the viewer
 * may use ({@link OnboardingAction}), but hiding is a convenience. Actions never take an actor, reviewer,
 * school, transaction or status from the request: the application is identified by its public code, the
 * actor is the authenticated principal, and the services validate each transition inside the transaction
 * that performs it. Every form posts with CSRF protection and redirects back (POST/redirect/GET).
 */
@Slf4j
@Controller
@RequestMapping(OnboardingListQuery.PATH)
@RequiredArgsConstructor
public class OnboardingWebController {

    public static final String NAV_KEY = "onboarding";

    /** Tabs of the detail page, in display order. "billing" needs SUBSCRIPTION_READ or PAYMENT_READ. */
    public static final List<String> TABS = List.of("overview", "school", "documents", "billing", "provisioning", "activity");

    private static final Pattern CODE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,49}$");
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]{1,64}@[^\\s@]{1,190}\\.[^\\s@]{2,}$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9 ()-]{7,20}$");
    private static final int MAX_TEXT = 1000;

    private final OnboardingManagementService managementService;
    private final OnboardingService onboardingService;
    private final SchoolOnboardingWorkflowService workflowService;
    private final SchoolDetailService schoolDetailService;
    private final SchoolViewHelper viewHelper;
    private final OnboardingViewHelper onboardingViewHelper;

    @ModelAttribute("vh")
    public SchoolViewHelper viewHelper() {
        return viewHelper;
    }

    @ModelAttribute("ov")
    public OnboardingViewHelper onboardingViewHelper() {
        return onboardingViewHelper;
    }

    // ============================== Overview + list ==============================

    @GetMapping
    @PreAuthorize(OnboardingWebAccess.READ)
    public String list(@RequestParam(required = false) String q,
                       @RequestParam(required = false) String stage,
                       @RequestParam(required = false) String status,
                       @RequestParam(required = false) String plan,
                       @RequestParam(required = false) String payment,
                       @RequestParam(required = false) String from,
                       @RequestParam(required = false) String to,
                       @RequestParam(required = false) String sort,
                       @RequestParam(required = false) String dir,
                       @RequestParam(required = false) Integer page,
                       @RequestParam(required = false) Integer size,
                       @AuthenticationPrincipal PlatformUserDetails viewer,
                       Model model) {
        OnboardingListQuery query = OnboardingListQuery.parse(q, stage, status, plan, payment, from, to, sort, dir, page, size);
        boolean showPlans = viewer.hasPermission("SUBSCRIPTION_READ");
        boolean showPayments = viewer.hasPermission("PAYMENT_READ");

        // Each section fails on its own: a broken query shows an error state, not an error page.
        OnboardingViews.Overview overview = null;
        try {
            overview = managementService.overview(8);
        } catch (DataAccessException ex) {
            log.error("Onboarding overview could not be loaded", ex);
        }
        Page<OnboardingViews.ListRow> rows = null;
        try {
            rows = managementService.search(query.criteria(), query.pageable());
        } catch (DataAccessException ex) {
            log.error("Onboarding list could not be loaded", ex);
        }

        model.addAttribute("query", query);
        model.addAttribute("overview", overview);
        model.addAttribute("kpis", overview == null ? List.of() : stageKpis(overview, query));
        model.addAttribute("rows", rows);
        model.addAttribute("showPlans", showPlans);
        model.addAttribute("showPayments", showPayments);
        model.addAttribute("stages", OnboardingStage.values());
        model.addAttribute("statuses", OnboardingStatus.values());
        model.addAttribute("paymentStatuses", PaymentStatus.values());
        model.addAttribute("planCodes", showPlans ? safePlanCodes() : List.of());
        model.addAttribute("pageSizes", List.of(10, 20, 50));
        model.addAttribute("page", new WebPage("Platform", "Onboarding",
                "School applications from submission to a live tenant.", NAV_KEY,
                List.of(new WebPage.Crumb("Onboarding", null))));
        return "app/onboarding/list";
    }

    private List<String> safePlanCodes() {
        try {
            return managementService.planCodesInUse();
        } catch (DataAccessException ex) {
            log.warn("Plan filter options could not be loaded: {}", ex.getMessage());
            return List.of();
        }
    }

    /** One overview card: a stage, its count, and a link to the list filtered by it. */
    public record Kpi(String key, String label, long value, String icon, String tone, String hint, String href,
                      boolean selected) {
    }

    /** The Total card followed by one card per stage; every status is in exactly one stage, so they add up. */
    static List<Kpi> stageKpis(OnboardingViews.Overview overview, OnboardingListQuery query) {
        List<Kpi> kpis = new ArrayList<>();
        boolean onlyStage = query.q() == null && query.status() == null && query.plan() == null
                && query.payment() == null && query.from() == null && query.to() == null;
        kpis.add(new Kpi("total", "All applications", overview.total(), "user-plus", "primary", "Every status",
                OnboardingListQuery.stageUrl(null), !query.filtered()));
        for (OnboardingStage stage : OnboardingStage.values()) {
            kpis.add(new Kpi(stage.name().toLowerCase(Locale.ROOT), stage.label(),
                    overview.byStage().getOrDefault(stage, 0L), stage.icon(), stage.tone(), stage.hint(),
                    OnboardingListQuery.stageUrl(stage), onlyStage && stage == query.stage()));
        }
        return List.copyOf(kpis);
    }

    // ============================== Detail ==============================

    @GetMapping("/{code}")
    @PreAuthorize(OnboardingWebAccess.READ)
    public String detail(@PathVariable String code,
                         @RequestParam(required = false) String tab,
                         @AuthenticationPrincipal PlatformUserDetails viewer,
                         Model model) {
        OnboardingViews.Detail d = load(code);
        boolean billing = viewer.hasPermission("SUBSCRIPTION_READ") || viewer.hasPermission("PAYMENT_READ");
        List<String> tabs = TABS.stream().filter(t -> billing || !"billing".equals(t)).toList();
        String activeTab = tab != null && tabs.contains(tab) ? tab : "overview";

        Set<OnboardingAction> allowed = allowedActions(d, viewer);
        model.addAttribute("d", d);
        model.addAttribute("app", d.application());
        model.addAttribute("school", d.school());
        model.addAttribute("tab", activeTab);
        model.addAttribute("tabs", tabs.stream().map(t -> new Tab(t, tabLabel(t), detailPath(d, t))).toList());
        model.addAttribute("actions", allowed);
        model.addAttribute("actionList", List.copyOf(allowed));
        model.addAttribute("actionKeys", allowed.stream().map(Enum::name).collect(java.util.stream.Collectors.toSet()));
        model.addAttribute("adminEmailDefault", d.contacts().stream().filter(c -> c.isPrimary() && c.email() != null)
                .map(c -> c.email()).findFirst().orElse(d.school() != null ? d.school().email() : null));
        model.addAttribute("canVerifyDocuments", viewer.hasPermission("ONBOARDING_VERIFY"));
        model.addAttribute("plans", allowed.contains(OnboardingAction.SELECT_PLAN)
                ? managementService.selectablePlans(d.application().id()) : List.of());
        model.addAttribute("paymentMethods", PaymentMethod.values());
        model.addAttribute("adminRoles", List.of(PlatformRole.SCHOOL_OWNER, PlatformRole.SCHOOL_ADMIN));
        String title = d.school() != null ? d.school().schoolName() : d.application().onboardingCode();
        model.addAttribute("page", new WebPage("Onboarding", title, d.application().onboardingCode(), NAV_KEY,
                List.of(new WebPage.Crumb("Onboarding", OnboardingListQuery.PATH), new WebPage.Crumb(title, null))));
        return "app/onboarding/detail";
    }

    public record Tab(String key, String label, String href) {
    }

    /** Shown once after an administrator account is created (flash attribute, never stored or logged). */
    public record AdminCredentials(String email, String temporaryPassword) {
    }

    private static String tabLabel(String key) {
        return switch (key) {
            case "school" -> "School & contacts";
            case "billing" -> "Plan & payment";
            case "activity" -> "Activity";
            case "documents" -> "Documents";
            case "provisioning" -> "Provisioning";
            default -> "Overview";
        };
    }

    /** Actions that apply to the application and whose permissions the viewer holds (display + early refusal). */
    static Set<OnboardingAction> allowedActions(OnboardingViews.Detail d, PlatformUserDetails viewer) {
        Set<OnboardingAction> allowed = EnumSet.noneOf(OnboardingAction.class);
        for (OnboardingAction action : d.applicableActions()) {
            if (action.permissions().stream().allMatch(viewer::hasPermission)) {
                allowed.add(action);
            }
        }
        return allowed;
    }

    // ============================== Review ==============================

    @PostMapping("/{code}/verify")
    @PreAuthorize(OnboardingWebAccess.VERIFY)
    public String verify(@PathVariable String code, @RequestParam(required = false) String notes,
                         RedirectAttributes redirect) {
        OnboardingViews.Detail d = load(code);
        String clean = optionalText(notes);
        if (!guard(d, OnboardingAction.VERIFY, redirect) || !withinLimit(clean, redirect)) {
            return redirectTo(d, null);
        }
        return run(d, null, redirect, () -> {
            onboardingService.verifyOnboarding(d.application().id(), new VerifyOnboardingRequest(true, clean));
            return "Application verified. Select a plan next.";
        });
    }

    @PostMapping("/{code}/request-info")
    @PreAuthorize(OnboardingWebAccess.VERIFY)
    public String requestInformation(@PathVariable String code, @RequestParam(required = false) String notes,
                                     RedirectAttributes redirect) {
        OnboardingViews.Detail d = load(code);
        String clean = optionalText(notes);
        if (!guard(d, OnboardingAction.REQUEST_INFO, redirect)) {
            return redirectTo(d, null);
        }
        if (clean == null) {
            redirect.addFlashAttribute("flashError", "Describe the information or documents the school must provide.");
            return redirectTo(d, null);
        }
        if (!withinLimit(clean, redirect)) {
            return redirectTo(d, null);
        }
        return run(d, null, redirect, () -> {
            onboardingService.verifyOnboarding(d.application().id(), new VerifyOnboardingRequest(false, clean));
            return "Information requested. The application waits for the school.";
        });
    }

    @PostMapping("/{code}/reject")
    @PreAuthorize(OnboardingWebAccess.APPROVE)
    public String reject(@PathVariable String code, @RequestParam(required = false) String reason,
                         RedirectAttributes redirect) {
        OnboardingViews.Detail d = load(code);
        String clean = optionalText(reason);
        if (!guard(d, OnboardingAction.REJECT, redirect)) {
            return redirectTo(d, null);
        }
        if (clean == null) {
            redirect.addFlashAttribute("flashError", "Please give a reason for rejecting the application.");
            return redirectTo(d, null);
        }
        if (!withinLimit(clean, redirect)) {
            return redirectTo(d, null);
        }
        return run(d, null, redirect, () -> {
            onboardingService.rejectOnboarding(d.application().id(), new RejectOnboardingRequest(clean));
            return "Application rejected.";
        });
    }

    @PostMapping("/{code}/approve")
    @PreAuthorize(OnboardingWebAccess.APPROVE)
    public String approve(@PathVariable String code, @RequestParam(required = false) String notes,
                          RedirectAttributes redirect) {
        OnboardingViews.Detail d = load(code);
        String clean = optionalText(notes);
        if (!guard(d, OnboardingAction.APPROVE, redirect) || !withinLimit(clean, redirect)) {
            return redirectTo(d, null);
        }
        return run(d, null, redirect, () -> {
            WorkflowApproveRequest request = new WorkflowApproveRequest();
            request.setNotes(clean);
            workflowService.approveOnboarding(d.application().id(), request);
            return "Application approved. It is ready for provisioning.";
        });
    }

    // ============================== Plan and payment ==============================

    @PostMapping("/{code}/plan")
    @PreAuthorize(OnboardingWebAccess.UPDATE)
    public String selectPlan(@PathVariable String code, @RequestParam(required = false) String planId,
                             RedirectAttributes redirect) {
        OnboardingViews.Detail d = load(code);
        if (!guard(d, OnboardingAction.SELECT_PLAN, redirect)) {
            return redirectTo(d, "billing");
        }
        UUID id = parseUuid(planId);
        // Only a plan offered to this school (active public plan or its own custom plan) may be chosen.
        OnboardingViews.PlanOption plan = id == null ? null : managementService.selectablePlans(d.application().id())
                .stream().filter(p -> p.id().equals(id)).findFirst().orElse(null);
        if (plan == null) {
            redirect.addFlashAttribute("flashError", "Choose one of the available plans.");
            return redirectTo(d, "billing");
        }
        return run(d, "billing", redirect, () -> {
            PlanSelectionRequest request = new PlanSelectionRequest();
            request.setPlanId(plan.id());
            workflowService.selectPlan(d.application().id(), request);
            return "Plan " + plan.planCode() + " selected. Request or waive the payment next.";
        });
    }

    @PostMapping("/{code}/payment/request")
    @PreAuthorize(OnboardingWebAccess.UPDATE)
    public String requestPayment(@PathVariable String code, @RequestParam(required = false) String method,
                                 @RequestParam(required = false) String notes, RedirectAttributes redirect) {
        OnboardingViews.Detail d = load(code);
        PaymentMethod paymentMethod = parseEnum(PaymentMethod.class, method);
        String clean = optionalText(notes);
        if (!guard(d, OnboardingAction.REQUEST_MANUAL_PAYMENT, redirect)) {
            return redirectTo(d, "billing");
        }
        if (paymentMethod == null) {
            redirect.addFlashAttribute("flashError", "Choose how the school will pay.");
            return redirectTo(d, "billing");
        }
        if (!withinLimit(clean, redirect)) {
            return redirectTo(d, "billing");
        }
        return run(d, "billing", redirect, () -> {
            managementService.requestManualPayment(d.application().id(), paymentMethod, clean);
            return "Offline payment requested. Confirm it here once the money has been received.";
        });
    }

    @PostMapping("/{code}/payment/confirm")
    @PreAuthorize(OnboardingWebAccess.CONFIRM_PAYMENT)
    public String confirmPayment(@PathVariable String code, @RequestParam(required = false) String method,
                                 @RequestParam(required = false) String reference,
                                 @RequestParam(required = false) String notes, RedirectAttributes redirect) {
        OnboardingViews.Detail d = load(code);
        PaymentMethod paymentMethod = parseEnum(PaymentMethod.class, method);
        String cleanReference = optionalText(reference);
        String clean = optionalText(notes);
        if (!guard(d, OnboardingAction.CONFIRM_MANUAL_PAYMENT, redirect)) {
            return redirectTo(d, "billing");
        }
        if (paymentMethod == null || cleanReference == null) {
            redirect.addFlashAttribute("flashError", "Enter the payment method and the bank or cheque reference.");
            return redirectTo(d, "billing");
        }
        if (cleanReference.length() > 100) {
            redirect.addFlashAttribute("flashError", "The reference must not exceed 100 characters.");
            return redirectTo(d, "billing");
        }
        if (!withinLimit(clean, redirect)) {
            return redirectTo(d, "billing");
        }
        return run(d, "billing", redirect, () -> {
            managementService.confirmManualPayment(d.application().id(), paymentMethod, cleanReference, clean);
            return "Payment recorded as received. The application is ready for approval.";
        });
    }

    @PostMapping("/{code}/payment/waive")
    @PreAuthorize(OnboardingWebAccess.WAIVE)
    public String waivePayment(@PathVariable String code, @RequestParam(required = false) String reason,
                               @RequestParam(required = false) String reference, RedirectAttributes redirect) {
        OnboardingViews.Detail d = load(code);
        String clean = optionalText(reason);
        String cleanReference = optionalText(reference);
        if (!guard(d, OnboardingAction.WAIVE_PAYMENT, redirect)) {
            return redirectTo(d, "billing");
        }
        if (clean == null) {
            redirect.addFlashAttribute("flashError", "Please give a reason for waiving the payment.");
            return redirectTo(d, "billing");
        }
        if (!withinLimit(clean, redirect)) {
            return redirectTo(d, "billing");
        }
        if (cleanReference != null && cleanReference.length() > 100) {
            redirect.addFlashAttribute("flashError", "The reference must not exceed 100 characters.");
            return redirectTo(d, "billing");
        }
        return run(d, "billing", redirect, () -> {
            workflowService.waivePayment(d.application().id(), PaymentWaiverRequest.builder()
                    .reason(clean).reference(cleanReference).build());
            return "Payment waived. The application is ready for approval.";
        });
    }

    // ============================== Provisioning and activation ==============================

    /** Starts provisioning (APPROVED) or retries / resumes it (failed or stopped). */
    @PostMapping("/{code}/provision")
    @PreAuthorize(OnboardingWebAccess.PROVISION)
    public String provision(@PathVariable String code, RedirectAttributes redirect) {
        OnboardingViews.Detail d = load(code);
        boolean start = OnboardingAction.PROVISION.appliesTo(d.facts());
        if (!start && !guard(d, OnboardingAction.RETRY_PROVISIONING, redirect)) {
            return redirectTo(d, "provisioning");
        }
        return run(d, "provisioning", redirect, () -> {
            WorkflowProvisionResponse result = workflowService.provisionTenant(d.application().id(), null);
            if (result.getOnboardingStatus() != OnboardingStatus.PROVISIONED) {
                // Never report success unless the backend says the tenant is provisioned.
                throw new BusinessException("Provisioning did not finish. Reload the page to see its current state.");
            }
            return "Tenant provisioned and its database initialized. Create the school administrator next.";
        });
    }

    @PostMapping("/{code}/admin")
    @PreAuthorize(OnboardingWebAccess.ADMIN_CREATE)
    public String createAdmin(@PathVariable String code,
                              @RequestParam(required = false) String firstName,
                              @RequestParam(required = false) String lastName,
                              @RequestParam(required = false) String email,
                              @RequestParam(required = false) String phone,
                              @RequestParam(required = false) String role,
                              RedirectAttributes redirect) {
        OnboardingViews.Detail d = load(code);
        if (!guard(d, OnboardingAction.CREATE_ADMIN, redirect)) {
            return redirectTo(d, "provisioning");
        }
        String cleanFirst = optionalText(firstName);
        String cleanLast = optionalText(lastName);
        String cleanEmail = optionalText(email);
        String cleanPhone = optionalText(phone);
        PlatformRole adminRole = role == null || role.isBlank() ? PlatformRole.SCHOOL_OWNER : parseEnum(PlatformRole.class, role);
        String error = null;
        if (cleanFirst == null || cleanFirst.length() > 100 || (cleanLast != null && cleanLast.length() > 100)) {
            error = "Enter the administrator's first name (up to 100 characters).";
        } else if (cleanEmail == null || cleanEmail.length() > 254 || !EMAIL.matcher(cleanEmail).matches()) {
            error = "Enter a valid e-mail address for the administrator.";
        } else if (cleanPhone != null && !PHONE.matcher(cleanPhone).matches()) {
            error = "Enter a valid phone number, or leave it empty.";
        } else if (adminRole != PlatformRole.SCHOOL_OWNER && adminRole != PlatformRole.SCHOOL_ADMIN) {
            error = "The administrator must be a school owner or a school admin.";
        }
        if (error != null) {
            redirect.addFlashAttribute("flashError", error);
            return redirectTo(d, "provisioning");
        }
        return run(d, "provisioning", redirect, () -> {
            InitialSchoolAdminResponse admin = workflowService.createInitialAdmin(d.application().id(),
                    InitialSchoolAdminRequest.builder().firstName(cleanFirst).lastName(cleanLast)
                            .email(cleanEmail.toLowerCase(Locale.ROOT)).phone(cleanPhone).role(adminRole).build());
            if (admin.getTemporaryPassword() != null) {
                redirect.addFlashAttribute("adminCredentials",
                        new AdminCredentials(admin.getEmail(), admin.getTemporaryPassword()));
                return "School administrator created. Activate the school next.";
            }
            return "This school already had that administrator account; it was kept unchanged. Activate the school next.";
        });
    }

    @PostMapping("/{code}/activate")
    @PreAuthorize(OnboardingWebAccess.ACTIVATE)
    public String activate(@PathVariable String code, @RequestParam(required = false) String notes,
                           RedirectAttributes redirect) {
        OnboardingViews.Detail d = load(code);
        String clean = optionalText(notes);
        if (!guard(d, OnboardingAction.ACTIVATE, redirect) || !withinLimit(clean, redirect)) {
            return redirectTo(d, "provisioning");
        }
        return run(d, "provisioning", redirect, () -> {
            WorkflowActivationResponse result = managementService.activate(d.application().id(), clean);
            if (result.getOnboardingStatus() != OnboardingStatus.ACTIVE) {
                throw new BusinessException("Activation did not finish. Reload the page to see its current state.");
            }
            return "School activated. Its tenant is live and its administrator can sign in.";
        });
    }

    // ============================== Documents ==============================

    @PostMapping("/{code}/documents/{documentId}/verify")
    @PreAuthorize(OnboardingWebAccess.VERIFY)
    public String verifyDocument(@PathVariable String code, @PathVariable UUID documentId,
                                 @AuthenticationPrincipal PlatformUserDetails viewer, RedirectAttributes redirect) {
        OnboardingViews.Detail d = load(code);
        if (d.school() == null) {
            throw new WebPageNotFoundException();
        }
        return run(d, "documents", redirect, () -> {
            // The reviewer is the authenticated user (the service also requires it to equal the principal).
            schoolDetailService.verifyDocument(d.school().id(), documentId, viewer.getUserId());
            return "Document verified.";
        });
    }

    @PostMapping("/{code}/documents/{documentId}/reject")
    @PreAuthorize(OnboardingWebAccess.VERIFY)
    public String rejectDocument(@PathVariable String code, @PathVariable UUID documentId,
                                 @RequestParam(required = false) String reason,
                                 @AuthenticationPrincipal PlatformUserDetails viewer, RedirectAttributes redirect) {
        OnboardingViews.Detail d = load(code);
        if (d.school() == null) {
            throw new WebPageNotFoundException();
        }
        String clean = optionalText(reason);
        if (clean == null) {
            redirect.addFlashAttribute("flashError", "Please give a reason for rejecting the document.");
            return redirectTo(d, "documents");
        }
        if (!withinLimit(clean, redirect)) {
            return redirectTo(d, "documents");
        }
        return run(d, "documents", redirect, () -> {
            schoolDetailService.rejectDocument(d.school().id(), documentId, viewer.getUserId(), clean);
            return "Document rejected.";
        });
    }

    // ============================== Helpers ==============================

    /** The application with this public code, or a 404 page. */
    private OnboardingViews.Detail load(String code) {
        if (code == null || !CODE.matcher(code).matches()) {
            throw new WebPageNotFoundException();
        }
        return managementService.findByCode(code).orElseThrow(WebPageNotFoundException::new);
    }

    /** Early refusal with a clear message when the action does not apply to the application's current status. */
    private static boolean guard(OnboardingViews.Detail d, OnboardingAction action, RedirectAttributes redirect) {
        if (action.appliesTo(d.facts())) {
            return true;
        }
        redirect.addFlashAttribute("flashError", "\"" + action.label() + "\" is not available while the application is "
                + com.vidya.web.app.school.Labels.of(d.application().status()).toLowerCase(Locale.ROOT)
                + ". The page shows its current state.");
        return false;
    }

    /**
     * Runs an action and turns the expected refusals into a message on the same page. Programming errors
     * and authorization failures are not caught (error page / 403). Messages never carry internal details.
     */
    private String run(OnboardingViews.Detail d, String tab, RedirectAttributes redirect, Supplier<String> action) {
        try {
            redirect.addFlashAttribute("flashSuccess", action.get());
        } catch (TenantProvisioningException ex) {
            log.warn("Provisioning failed for onboarding {}: {}", d.application().onboardingCode(), ex.getMessage());
            redirect.addFlashAttribute("flashError", "Provisioning did not complete. The application is marked as "
                    + "failed and the school was not activated. You can retry; the technical details are in the server log.");
        } catch (InvalidStateTransitionException ex) {
            redirect.addFlashAttribute("flashError",
                    "That action is not allowed from the record's current status. It may already have been done; the page shows the latest state.");
        } catch (ResourceNotFoundException ex) {
            redirect.addFlashAttribute("flashError", "That record was not found for this application.");
        } catch (BusinessException | DuplicateResourceException ex) {
            String message = ex.getMessage();
            redirect.addFlashAttribute("flashError", message == null || message.isBlank() || message.length() > 300
                    ? "The action could not be completed." : message);
        } catch (ConcurrencyFailureException ex) {
            log.info("Concurrent change on onboarding {}: {}", d.application().onboardingCode(), ex.getMessage());
            redirect.addFlashAttribute("flashError",
                    "Someone else changed this application at the same time, so nothing was saved. Check the current state and try again.");
        } catch (DataIntegrityViolationException ex) {
            log.warn("Onboarding {} action refused by the database: {}", d.application().onboardingCode(), ex.getMessage());
            redirect.addFlashAttribute("flashError", "The action could not be saved. Reload the page and try again.");
        }
        return redirectTo(d, tab);
    }

    private static String detailPath(OnboardingViews.Detail d, String tab) {
        UriComponentsBuilder b = UriComponentsBuilder.fromPath(OnboardingListQuery.PATH)
                .pathSegment(d.application().onboardingCode());
        if (tab != null && !"overview".equals(tab)) {
            b.queryParam("tab", tab);
        }
        return b.encode().build().toUriString();
    }

    private static String redirectTo(OnboardingViews.Detail d, String tab) {
        return "redirect:" + detailPath(d, tab);
    }

    private static String optionalText(String value) {
        if (value == null) {
            return null;
        }
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }

    private static boolean withinLimit(String text, RedirectAttributes redirect) {
        if (text != null && text.length() > MAX_TEXT) {
            redirect.addFlashAttribute("flashError", "The text must not exceed " + MAX_TEXT + " characters.");
            return false;
        }
        return true;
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
