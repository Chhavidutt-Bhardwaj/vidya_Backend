package com.vidya.web;

import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.common.exception.TenantProvisioningException;
import com.vidya.config.jackson.JacksonConfig;
import com.vidya.master.analytics.service.PlatformDashboardService;
import com.vidya.master.onboarding.dto.RejectOnboardingRequest;
import com.vidya.master.onboarding.dto.VerifyOnboardingRequest;
import com.vidya.master.onboarding.entity.OnboardingSource;
import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.onboarding.entity.OnboardingStep;
import com.vidya.master.onboarding.entity.PerformerType;
import com.vidya.master.onboarding.management.OnboardingAction;
import com.vidya.master.onboarding.management.OnboardingManagementService;
import com.vidya.master.onboarding.management.OnboardingStage;
import com.vidya.master.onboarding.management.OnboardingViews;
import com.vidya.master.onboarding.service.OnboardingService;
import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.school.dto.SchoolContactResponse;
import com.vidya.master.school.dto.SchoolDocumentResponse;
import com.vidya.master.school.entity.DocumentVerificationStatus;
import com.vidya.master.school.entity.SchoolBoard;
import com.vidya.master.school.entity.SchoolContactType;
import com.vidya.master.school.entity.SchoolDocumentType;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.school.entity.SchoolType;
import com.vidya.master.school.service.SchoolDetailService;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.master.workflow.admin.dto.InitialSchoolAdminRequest;
import com.vidya.master.workflow.admin.dto.InitialSchoolAdminResponse;
import com.vidya.master.workflow.dto.PlanSelectionRequest;
import com.vidya.master.workflow.dto.WorkflowProvisionResponse;
import com.vidya.master.workflow.service.SchoolOnboardingWorkflowService;
import com.vidya.security.access.service.EffectiveAccess;
import com.vidya.security.config.CustomAccessDeniedHandler;
import com.vidya.security.config.CustomAuthenticationEntryPoint;
import com.vidya.security.config.SecurityConfig;
import com.vidya.security.dto.PlatformUserResponse;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.jwt.JwtTokenProvider;
import com.vidya.security.service.AuthService;
import com.vidya.security.service.PlatformUserDetailsService;
import com.vidya.security.service.TenantAuthorizationService;
import com.vidya.security.session.entity.UserSession;
import com.vidya.security.session.service.SessionService;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.tenant.registry.TenantRegistryService;
import com.vidya.web.app.onboarding.OnboardingViewHelper;
import com.vidya.web.app.onboarding.OnboardingWebController;
import com.vidya.web.app.school.SchoolViewHelper;
import com.vidya.web.error.WebNotFoundController;
import com.vidya.web.layout.WebNavigation;
import com.vidya.web.security.WebSecurityConfig;
import com.vidya.web.security.WebSessionAttributes;
import com.vidya.web.security.WebSessionManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Step 3.4: Onboarding pages through the real web security chain (session + CSRF), method security, the
 * real controller and Thymeleaf templates. Only the database-backed services are mocked; database
 * behaviour is covered by {@code OnboardingManagementPostgresIntegrationTest}.
 */
@WebMvcTest(controllers = {OnboardingWebController.class, WebNotFoundController.class})
@Import({WebSecurityConfig.class, WebSessionManager.class, WebNavigation.class, SecurityConfig.class,
        CustomAuthenticationEntryPoint.class, CustomAccessDeniedHandler.class, JacksonConfig.class,
        SchoolViewHelper.class, OnboardingViewHelper.class})
class OnboardingWebTest {

    private static final String EMAIL = "ops@vidya.test";
    private static final String CODE = "ONB-AB12CD34";
    private static final String DETAIL = "/app/onboarding/" + CODE;
    /** A Super Admin's effective access holds every permission (resolved from the database). */
    private static final Set<String> ALL = Set.of("ONBOARDING_READ", "ONBOARDING_UPDATE", "ONBOARDING_VERIFY",
            "ONBOARDING_APPROVE", "ONBOARDING_ACTIVATE", "ONBOARDING_PAYMENT_WAIVE", "ONBOARDING_ADMIN_CREATE",
            "TENANT_PROVISION", "PAYMENT_READ", "PAYMENT_MANUAL_CONFIRM", "SUBSCRIPTION_READ", "SCHOOL_READ");

    @Autowired private MockMvc mvc;

    @MockitoBean private OnboardingManagementService managementService;
    @MockitoBean private OnboardingService onboardingService;
    @MockitoBean private SchoolOnboardingWorkflowService workflowService;
    @MockitoBean private SchoolDetailService schoolDetailService;
    @MockitoBean private AuthService authService;
    @MockitoBean private SessionService sessionService;
    @MockitoBean private PlatformUserDetailsService userDetailsService;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private TenantRegistryService tenantRegistryService;
    @MockitoBean private TenantAuthorizationService tenantAuthorizationService;
    @MockitoBean private PlatformDashboardService platformDashboardService;

    private UUID userId;
    private UUID dbSessionId;
    private UUID onboardingId;
    private UUID schoolId;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        dbSessionId = UUID.randomUUID();
        onboardingId = UUID.randomUUID();
        schoolId = UUID.randomUUID();
        when(sessionService.find(dbSessionId)).thenReturn(Optional.of(mock(UserSession.class)));
        when(sessionService.validateAndTouch(dbSessionId, userId)).thenReturn(true);
        when(managementService.overview(anyInt())).thenReturn(overview());
        when(managementService.search(any(), any(Pageable.class)))
                .thenAnswer(i -> new PageImpl<>(List.of(row()), i.getArgument(1), 1));
        when(managementService.planCodesInUse()).thenReturn(List.of("GROWTH"));
        detailIn(OnboardingStatus.SUBMITTED, false, false, false);
    }

    private static int anyInt() {
        return org.mockito.ArgumentMatchers.anyInt();
    }

    // ================================================================== access

    @Test
    @DisplayName("Anonymous visitors are sent to the sign-in page; nothing is loaded")
    void anonymousRedirected() throws Exception {
        mvc.perform(get("/app/onboarding")).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
        mvc.perform(get(DETAIL)).andExpect(status().is3xxRedirection());
        mvc.perform(post(DETAIL + "/verify").with(csrf())).andExpect(status().is3xxRedirection());
        verifyNoInteractions(managementService, onboardingService, workflowService);
    }

    @Test
    @DisplayName("School owners and principals are refused even though SCHOOL_OWNER holds ONBOARDING_READ")
    void schoolAccountsRefused() throws Exception {
        for (PlatformRole role : List.of(PlatformRole.SCHOOL_OWNER, PlatformRole.PRINCIPAL)) {
            MockHttpSession session = signIn(role, ALL);
            mvc.perform(get("/app/onboarding").session(session)).andExpect(status().isForbidden());
            mvc.perform(get(DETAIL).session(session)).andExpect(status().isForbidden());
            mvc.perform(post(DETAIL + "/verify").with(csrf()).session(session)).andExpect(status().isForbidden());
        }
        verifyNoInteractions(managementService, onboardingService, workflowService);
    }

    @Test
    @DisplayName("Platform staff without ONBOARDING_READ are refused; with read only, no action is offered or allowed")
    void platformStaffPermissions() throws Exception {
        MockHttpSession none = signIn(PlatformRole.PLATFORM_STAFF, Set.of("DASHBOARD_READ"));
        mvc.perform(get("/app/onboarding").session(none)).andExpect(status().isForbidden());

        MockHttpSession readOnly = signIn(PlatformRole.PLATFORM_STAFF, Set.of("ONBOARDING_READ"));
        String html = mvc.perform(get(DETAIL).session(readOnly)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).doesNotContain("data-action=\"VERIFY\"").doesNotContain("data-action=\"REJECT\"")
                .doesNotContain("data-tab=\"billing\""); // no PAYMENT_READ / SUBSCRIPTION_READ
        mvc.perform(post(DETAIL + "/verify").with(csrf()).session(readOnly)).andExpect(status().isForbidden());
        mvc.perform(post(DETAIL + "/reject").with(csrf()).param("reason", "x").session(readOnly)).andExpect(status().isForbidden());
        mvc.perform(post(DETAIL + "/provision").with(csrf()).session(readOnly)).andExpect(status().isForbidden());
        verifyNoInteractions(onboardingService, workflowService);
    }

    @Test
    @DisplayName("Every state-changing form requires a CSRF token")
    void csrfRequired() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        for (String path : List.of("/verify", "/request-info", "/reject", "/approve", "/plan", "/payment/request",
                "/payment/confirm", "/payment/waive", "/provision", "/admin", "/activate",
                "/documents/" + UUID.randomUUID() + "/verify")) {
            // The web chain answers a missing/invalid token with the "session expired" sign-in page.
            mvc.perform(post(DETAIL + path).session(session).param("notes", "n").param("reason", "r"))
                    .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login?expired"));
        }
        verifyNoInteractions(onboardingService, workflowService, schoolDetailService);
    }

    @Test
    @DisplayName("The sidebar's Onboarding entry links to the module (no longer 'Soon')")
    void navigationEnabled() throws Exception {
        String html = mvc.perform(get("/app/onboarding").session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(html).contains("href=\"/app/onboarding\"");
    }

    // ================================================================== list

    @Test
    @DisplayName("List: stage cards add up to the total, rows show plan, payment (simulated flagged) and next step")
    void listRenders() throws Exception {
        String html = mvc.perform(get("/app/onboarding").session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(html).contains("data-kpi=\"total\"", "data-kpi=\"awaiting_review\"", "data-kpi=\"needs_attention\"",
                "Greenfield Public School", CODE, "GROWTH", "Razorpay (simulated)", "Verify application",
                "data-section=\"recent-activity\"", "data-section=\"status-counts\"");
        assertThat(html).doesNotContain(onboardingId.toString()); // internal ids are not shown
    }

    @Test
    @DisplayName("List: search, stage, status, plan, payment, dates, sort and page reach the query; bad values are ignored")
    void listFiltersParsed() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        mvc.perform(get("/app/onboarding").session(session)
                        .param("q", "  green  ").param("stage", "AWAITING_PAYMENT").param("plan", "GROWTH")
                        .param("payment", "PENDING").param("from", "2026-01-01").param("to", "2026-01-31")
                        .param("sort", "name").param("dir", "asc").param("page", "2").param("size", "50"))
                .andExpect(status().isOk());
        ArgumentCaptor<OnboardingViews.SearchCriteria> criteria = ArgumentCaptor.forClass(OnboardingViews.SearchCriteria.class);
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(managementService).search(criteria.capture(), pageable.capture());
        OnboardingViews.SearchCriteria c = criteria.getValue();
        assertThat(c.search()).isEqualTo("green");
        assertThat(c.statuses()).containsExactlyInAnyOrder(OnboardingStatus.PLAN_SELECTED, OnboardingStatus.PAYMENT_PENDING);
        assertThat(c.planCode()).isEqualTo("GROWTH");
        assertThat(c.payment()).isEqualTo(OnboardingViews.PaymentFilter.of(PaymentStatus.PENDING));
        ZoneId ist = ZoneId.of("Asia/Kolkata");
        assertThat(c.from()).isEqualTo(LocalDate.of(2026, 1, 1).atStartOfDay(ist).toInstant());
        assertThat(c.to()).isEqualTo(LocalDate.of(2026, 2, 1).atStartOfDay(ist).toInstant());
        assertThat(pageable.getValue().getPageNumber()).isEqualTo(2);
        assertThat(pageable.getValue().getPageSize()).isEqualTo(50);
        assertThat(pageable.getValue().getSort().getOrderFor("school.schoolName")).isNotNull();
    }

    @Test
    @DisplayName("List: unknown filter values, injected sort keys and oversized pages fall back to safe defaults")
    void listRejectsBadInput() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        String html = mvc.perform(get("/app/onboarding").session(session)
                        .param("stage", "NOPE").param("status", "DROP TABLE").param("payment", "x' OR 1=1")
                        .param("plan", "<script>").param("sort", "school.tenantId").param("size", "100000")
                        .param("from", "2026-13-45").param("to", "nope"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        ArgumentCaptor<OnboardingViews.SearchCriteria> criteria = ArgumentCaptor.forClass(OnboardingViews.SearchCriteria.class);
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(managementService).search(criteria.capture(), pageable.capture());
        assertThat(criteria.getValue().statuses()).hasSize(OnboardingStatus.values().length);
        assertThat(criteria.getValue().planCode()).isNull();
        assertThat(criteria.getValue().payment()).isEqualTo(OnboardingViews.PaymentFilter.ANY);
        assertThat(criteria.getValue().from()).isNull();
        assertThat(pageable.getValue().getPageSize()).isEqualTo(20);
        assertThat(pageable.getValue().getSort().getOrderFor("startedAt")).isNotNull();
        assertThat(html).contains("data-field=\"date-error\"").doesNotContain("<script>");
    }

    @Test
    @DisplayName("List: empty state, filtered empty state, and an error state when the query fails")
    void listStates() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        when(managementService.search(any(), any(Pageable.class))).thenAnswer(i -> new PageImpl<>(List.of(), i.getArgument(1), 0));
        assertThat(body(get("/app/onboarding").session(session))).contains("data-state=\"empty\"", "No onboarding applications yet");
        assertThat(body(get("/app/onboarding").session(session).param("q", "zzz"))).contains("No applications match");

        when(managementService.search(any(), any(Pageable.class))).thenThrow(new DataAccessResourceFailureException("db down"));
        String html = body(get("/app/onboarding").session(session));
        assertThat(html).contains("data-state=\"error\"").doesNotContain("db down");
    }

    @Test
    @DisplayName("List: plan and payment columns and filters are hidden without SUBSCRIPTION_READ / PAYMENT_READ")
    void listHidesFinancialColumns() throws Exception {
        String html = body(get("/app/onboarding").session(signIn(PlatformRole.PLATFORM_STAFF, Set.of("ONBOARDING_READ"))));
        assertThat(html).doesNotContain("id=\"vd-plan\"").doesNotContain("id=\"vd-payment\"")
                .doesNotContain("GROWTH").doesNotContain("Razorpay");
    }

    // ================================================================== detail

    @Test
    @DisplayName("Detail: every tab renders real fields; unknown codes and malformed codes are 404")
    void detailTabs() throws Exception {
        detailIn(OnboardingStatus.PAYMENT_PENDING, true, true, false);
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        assertThat(body(get(DETAIL).session(session))).contains("data-panel=\"overview\"", "data-section=\"progress\"",
                "Greenfield Public School", "Asha Rao");
        assertThat(body(get(DETAIL).session(session).param("tab", "school"))).contains("data-panel=\"school\"", "Asha Rao");
        assertThat(body(get(DETAIL).session(session).param("tab", "billing"))).contains("data-panel=\"billing\"",
                "GROWTH", "INR 50,000.00", "data-field=\"simulated\"", "data-field=\"simulated-note\"",
                "data-action=\"CONFIRM_MANUAL_PAYMENT\"", "data-action=\"WAIVE_PAYMENT\"",
                // each payment code links to the payment directory searched by that code
                "href=\"/app/payments?q=TXN-GW\" data-field=\"payment-link\"><span class=\"vd-code\">TXN-GW</span></a>",
                "href=\"/app/payments?q=TXN-MAN\" data-field=\"payment-link\"><span class=\"vd-code\">TXN-MAN</span></a>");
        assertThat(body(get(DETAIL).session(session).param("tab", "provisioning"))).contains("data-panel=\"provisioning\"",
                "data-section=\"readiness\"");
        assertThat(body(get(DETAIL).session(session).param("tab", "activity"))).contains("data-panel=\"activity\"",
                "Application submitted", "Ops Admin").doesNotContain("secret@leak.test");
        assertThat(body(get(DETAIL).session(session).param("tab", "../../etc"))).contains("data-panel=\"overview\"");

        when(managementService.findByCode("ONB-MISSING1")).thenReturn(Optional.empty());
        mvc.perform(get("/app/onboarding/ONB-MISSING1").session(session)).andExpect(status().isNotFound());
        mvc.perform(get("/app/onboarding/bad code!").session(session)).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Documents: only http/https URLs are links; javascript: and data: are shown as text; reviewer named")
    void documentUrlSafety() throws Exception {
        String html = body(get(DETAIL).session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL)).param("tab", "documents"));
        assertThat(html).contains("href=\"https://files.vidya.test/noc.pdf\"", "data-unsafe-link", "By Ops Admin");
        assertThat(html).doesNotContain("javascript:alert").doesNotContain("href=\"data:");
    }

    // ================================================================== actions

    @Test
    @DisplayName("Verify: calls the service with verified=true; the actor is never taken from the request")
    void verifyAction() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        mvc.perform(post(DETAIL + "/verify").with(csrf()).session(session).param("notes", "Checked")
                        .param("verifiedBy", UUID.randomUUID().toString()).param("status", "ACTIVE"))
                .andExpect(redirectedUrl(DETAIL)).andExpect(flash().attributeExists("flashSuccess"));
        verify(onboardingService).verifyOnboarding(onboardingId, new VerifyOnboardingRequest(true, "Checked"));
    }

    @Test
    @DisplayName("Request info and reject need a reason; an empty reason changes nothing")
    void reasonsRequired() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        mvc.perform(post(DETAIL + "/request-info").with(csrf()).session(session).param("notes", "   "))
                .andExpect(redirectedUrl(DETAIL)).andExpect(flash().attributeExists("flashError"));
        mvc.perform(post(DETAIL + "/reject").with(csrf()).session(session))
                .andExpect(redirectedUrl(DETAIL)).andExpect(flash().attributeExists("flashError"));
        mvc.perform(post(DETAIL + "/reject").with(csrf()).session(session).param("reason", "x".repeat(1001)))
                .andExpect(flash().attributeExists("flashError"));
        verifyNoInteractions(onboardingService);

        mvc.perform(post(DETAIL + "/reject").with(csrf()).session(session).param("reason", "Duplicate school"))
                .andExpect(flash().attributeExists("flashSuccess"));
        verify(onboardingService).rejectOnboarding(onboardingId, new RejectOnboardingRequest("Duplicate school"));
    }

    @Test
    @DisplayName("An action that does not apply to the current status is refused before any service call")
    void inapplicableActionRefused() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL); // status SUBMITTED
        mvc.perform(post(DETAIL + "/approve").with(csrf()).session(session))
                .andExpect(redirectedUrl(DETAIL)).andExpect(flash().attributeExists("flashError"));
        mvc.perform(post(DETAIL + "/provision").with(csrf()).session(session))
                .andExpect(flash().attributeExists("flashError"));
        mvc.perform(post(DETAIL + "/activate").with(csrf()).session(session))
                .andExpect(flash().attributeExists("flashError"));
        verifyNoInteractions(workflowService);
    }

    @Test
    @DisplayName("A replay refused by the service (already done) shows a message, not an error page")
    void serviceRefusalShown() throws Exception {
        when(onboardingService.verifyOnboarding(any(), any()))
                .thenThrow(new InvalidStateTransitionException("SchoolOnboarding", "VERIFIED", "VERIFIED"));
        mvc.perform(post(DETAIL + "/verify").with(csrf()).session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL)))
                .andExpect(redirectedUrl(DETAIL))
                .andExpect(flash().attribute("flashError", org.hamcrest.Matchers.containsString("already")));
    }

    @Test
    @DisplayName("Concurrent change: optimistic lock failure becomes a 'changed at the same time' message")
    void concurrentChange() throws Exception {
        when(onboardingService.verifyOnboarding(any(), any())).thenThrow(new OptimisticLockingFailureException("v1 != v2"));
        mvc.perform(post(DETAIL + "/verify").with(csrf()).session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL)))
                .andExpect(flash().attribute("flashError", org.hamcrest.Matchers.containsString("at the same time")));
    }

    @Test
    @DisplayName("Programming errors are not swallowed: they produce the error page")
    void unexpectedErrorPropagates() throws Exception {
        when(onboardingService.verifyOnboarding(any(), any())).thenThrow(new IllegalStateException("bug"));
        MvcResult r = mvc.perform(post(DETAIL + "/verify").with(csrf()).session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL)))
                .andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(500);
        assertThat(r.getResponse().getContentAsString()).doesNotContain("bug");
    }

    @Test
    @DisplayName("Plan: only a plan offered to this school can be selected (a forged plan id is refused)")
    void planMustBeOffered() throws Exception {
        detailIn(OnboardingStatus.VERIFIED, false, false, false);
        UUID offered = UUID.randomUUID();
        when(managementService.selectablePlans(onboardingId)).thenReturn(List.of(new OnboardingViews.PlanOption(offered,
                "GROWTH", "Growth", 1, BillingCycle.ANNUAL, new BigDecimal("50000"), "INR", false)));
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        mvc.perform(post(DETAIL + "/plan").with(csrf()).session(session).param("planId", UUID.randomUUID().toString()))
                .andExpect(redirectedUrl(DETAIL + "?tab=billing")).andExpect(flash().attributeExists("flashError"));
        verifyNoInteractions(workflowService);

        mvc.perform(post(DETAIL + "/plan").with(csrf()).session(session).param("planId", offered.toString()))
                .andExpect(flash().attributeExists("flashSuccess"));
        ArgumentCaptor<PlanSelectionRequest> request = ArgumentCaptor.forClass(PlanSelectionRequest.class);
        verify(workflowService).selectPlan(eq(onboardingId), request.capture());
        assertThat(request.getValue().getPlanId()).isEqualTo(offered);
        assertThat(request.getValue().getDiscountAmount()).isNull(); // no discount from the browser
    }

    @Test
    @DisplayName("Manual payment: confirmation needs method and reference; the transaction is found on the server")
    void confirmPayment() throws Exception {
        detailIn(OnboardingStatus.PAYMENT_PENDING, true, true, false);
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        mvc.perform(post(DETAIL + "/payment/confirm").with(csrf()).session(session).param("method", "NEFT"))
                .andExpect(flash().attributeExists("flashError"));
        mvc.perform(post(DETAIL + "/payment/confirm").with(csrf()).session(session)
                        .param("method", "NEFT").param("reference", "UTR123").param("transactionCode", "TXN-FORGED"))
                .andExpect(redirectedUrl(DETAIL + "?tab=billing")).andExpect(flash().attributeExists("flashSuccess"));
        verify(managementService).confirmManualPayment(onboardingId, PaymentMethod.NEFT, "UTR123", null);

        // Without PAYMENT_MANUAL_CONFIRM the handler itself refuses.
        Set<String> noConfirm = new java.util.HashSet<>(ALL);
        noConfirm.remove("PAYMENT_MANUAL_CONFIRM");
        mvc.perform(post(DETAIL + "/payment/confirm").with(csrf()).session(signIn(PlatformRole.PLATFORM_ADMIN, noConfirm))
                .param("method", "NEFT").param("reference", "UTR9")).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Provisioning failure: a safe message, no internal details, and no success claimed")
    void provisioningFailure() throws Exception {
        detailIn(OnboardingStatus.APPROVED, true, false, false);
        when(workflowService.provisionTenant(onboardingId, null)).thenThrow(new TenantProvisioningException("t_ab12",
                "DATABASE_CREATING", "FATAL: password authentication failed for user \"postgres\" at 10.0.0.5"));
        MvcResult r = mvc.perform(post(DETAIL + "/provision").with(csrf()).session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL)))
                .andExpect(redirectedUrl(DETAIL + "?tab=provisioning")).andReturn();
        String message = String.valueOf(r.getFlashMap().get("flashError"));
        assertThat(message).contains("did not complete").doesNotContain("postgres").doesNotContain("10.0.0.5");
        assertThat(r.getFlashMap().containsKey("flashSuccess")).isFalse();
    }

    @Test
    @DisplayName("Provisioning success is reported only when the backend returns PROVISIONED")
    void provisioningSuccessOnlyWhenConfirmed() throws Exception {
        detailIn(OnboardingStatus.APPROVED, true, false, false);
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        when(workflowService.provisionTenant(onboardingId, null)).thenReturn(WorkflowProvisionResponse.builder()
                .onboardingStatus(OnboardingStatus.PROVISIONING).build());
        mvc.perform(post(DETAIL + "/provision").with(csrf()).session(session))
                .andExpect(flash().attributeExists("flashError"));
        when(workflowService.provisionTenant(onboardingId, null)).thenReturn(WorkflowProvisionResponse.builder()
                .onboardingStatus(OnboardingStatus.PROVISIONED).build());
        mvc.perform(post(DETAIL + "/provision").with(csrf()).session(session))
                .andExpect(flash().attributeExists("flashSuccess"));
    }

    @Test
    @DisplayName("Administrator: validated form; the temporary password is handed over once, as a flash attribute")
    void createAdmin() throws Exception {
        detailIn(OnboardingStatus.PROVISIONED, true, false, false);
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        mvc.perform(post(DETAIL + "/admin").with(csrf()).session(session).param("firstName", "Asha").param("email", "not-an-email"))
                .andExpect(flash().attributeExists("flashError"));
        mvc.perform(post(DETAIL + "/admin").with(csrf()).session(session).param("firstName", "Asha")
                .param("email", "owner@greenfield.test").param("role", "PLATFORM_SUPER_ADMIN"))
                .andExpect(flash().attributeExists("flashError"));
        verifyNoInteractions(workflowService);

        when(workflowService.createInitialAdmin(eq(onboardingId), any())).thenReturn(InitialSchoolAdminResponse.builder()
                .email("owner@greenfield.test").temporaryPassword("Tmp#Pass1234").role(PlatformRole.SCHOOL_OWNER).build());
        MvcResult r = mvc.perform(post(DETAIL + "/admin").with(csrf()).session(session).param("firstName", "Asha")
                        .param("lastName", "Rao").param("email", "Owner@Greenfield.test").param("password", "chosen-by-browser"))
                .andExpect(redirectedUrl(DETAIL + "?tab=provisioning")).andReturn();
        assertThat(r.getFlashMap().get("adminCredentials")).isEqualTo(
                new OnboardingWebController.AdminCredentials("owner@greenfield.test", "Tmp#Pass1234"));
        ArgumentCaptor<InitialSchoolAdminRequest> request = ArgumentCaptor.forClass(InitialSchoolAdminRequest.class);
        verify(workflowService).createInitialAdmin(eq(onboardingId), request.capture());
        assertThat(request.getValue().getPassword()).as("password never taken from the browser").isNull();
        assertThat(request.getValue().getRole()).isEqualTo(PlatformRole.SCHOOL_OWNER);

        // Shown once on the next page view, then gone.
        String once = mvc.perform(get(DETAIL).session(session).flashAttrs(r.getFlashMap())).andReturn().getResponse().getContentAsString();
        assertThat(once).contains("Tmp#Pass1234");
        assertThat(body(get(DETAIL).session(session))).doesNotContain("Tmp#Pass1234");
    }

    @Test
    @DisplayName("Document verification uses the signed-in reviewer, never a browser value")
    void documentReviewer() throws Exception {
        UUID documentId = UUID.randomUUID();
        mvc.perform(post(DETAIL + "/documents/" + documentId + "/verify").with(csrf())
                        .session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL)).param("reviewerId", UUID.randomUUID().toString()))
                .andExpect(redirectedUrl(DETAIL + "?tab=documents"));
        verify(schoolDetailService).verifyDocument(schoolId, documentId, userId);
    }

    // ================================================================== fixtures

    private String body(org.springframework.test.web.servlet.RequestBuilder request) throws Exception {
        return mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private OnboardingViews.Overview overview() {
        Map<OnboardingStatus, Long> byStatus = new EnumMap<>(OnboardingStatus.class);
        for (OnboardingStatus s : OnboardingStatus.values()) {
            byStatus.put(s, 1L);
        }
        Map<OnboardingStage, Long> byStage = new EnumMap<>(OnboardingStage.class);
        for (OnboardingStage stage : OnboardingStage.values()) {
            byStage.put(stage, (long) stage.statuses().size());
        }
        return new OnboardingViews.Overview(OnboardingStatus.values().length, byStatus, byStage, List.of(
                new OnboardingViews.ActivityItem(CODE, "Greenfield Public School", "ONBOARDING_SUBMITTED", "DRAFT",
                        "SUBMITTED", "Ops Admin", PerformerType.PLATFORM_USER, Instant.now(), Map.of())));
    }

    private OnboardingViews.ListRow row() {
        return new OnboardingViews.ListRow(onboardingId, CODE, "Greenfield Public School", "SCH-GREEN001",
                "office@greenfield.test", "Asha Rao", "asha@greenfield.test", OnboardingStatus.SUBMITTED,
                OnboardingStage.AWAITING_REVIEW, OnboardingSource.WEBSITE, Instant.now(), Instant.now(), Instant.now(),
                new OnboardingViews.PlanSummary("GROWTH", BillingCycle.ANNUAL, new BigDecimal("50000"), "INR", SubscriptionStatus.ACTIVE),
                new OnboardingViews.PaymentSummary("TXN-1", PaymentStatus.PENDING, PaymentProvider.RAZORPAY, true),
                OnboardingViews.nextStep(OnboardingStatus.SUBMITTED));
    }

    private void detailIn(OnboardingStatus status, boolean hasSubscription, boolean openManual, boolean hasAdmin) {
        UUID reviewer = UUID.randomUUID();
        OnboardingAction.Facts facts = new OnboardingAction.Facts(status, hasSubscription, openManual, false, hasAdmin);
        OnboardingViews.Detail d = new OnboardingViews.Detail(
                new OnboardingViews.Application(onboardingId, CODE, status, OnboardingStage.of(status), OnboardingSource.WEBSITE,
                        OnboardingStep.VERIFICATION, List.of(), null, Instant.now(), Instant.now(), null, Instant.now(),
                        OnboardingViews.nextStep(status)),
                new OnboardingViews.SchoolInfo(schoolId, "SCH-GREEN001", "Greenfield Public School", null, null,
                        SchoolBoard.CBSE, SchoolType.values()[0], "office@greenfield.test", "+919800000001", "javascript:alert(1)",
                        SchoolStatus.PENDING),
                List.of(new SchoolContactResponse(UUID.randomUUID(), schoolId, null, SchoolContactType.PRINCIPAL, "Asha Rao",
                        "Principal", "asha@greenfield.test", "+919800000002", null, true)),
                List.of(), List.of(),
                List.of(document("NOC", "https://files.vidya.test/noc.pdf", DocumentVerificationStatus.VERIFIED, reviewer),
                        document("Fire safety", "javascript:alert(document.cookie)", DocumentVerificationStatus.PENDING, null),
                        document("Trust deed", "data:text/html;base64,PHNjcmlwdD4=", DocumentVerificationStatus.PENDING, null)),
                Map.of(reviewer, "Ops Admin"),
                true, hasSubscription ? List.of(new OnboardingViews.SubscriptionView("SUB-1", "GROWTH", 1, BillingCycle.ANNUAL,
                        new BigDecimal("50000"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("50000"), "INR",
                        SubscriptionStatus.ACTIVE, LocalDate.now(), LocalDate.now().plusYears(1), Instant.now())) : List.of(),
                true, List.of(
                        new OnboardingViews.PaymentView("TXN-GW", new BigDecimal("50000"), "INR", PaymentStatus.SUCCESS,
                                PaymentProvider.RAZORPAY, PaymentMethod.UPI, "pay_123", false, true, null, Instant.now(), Instant.now()),
                        new OnboardingViews.PaymentView("TXN-MAN", new BigDecimal("50000"), "INR",
                                openManual ? PaymentStatus.INITIATED : PaymentStatus.SUCCESS, PaymentProvider.MANUAL,
                                PaymentMethod.NEFT, null, true, false, null, Instant.now(), null)),
                new OnboardingViews.Provisioning(false, null, null, null, null, null, null, null, null, null, null, false, false),
                List.of(),
                List.of(new OnboardingViews.ProgressStep("submitted", "Submitted", "done"),
                        new OnboardingViews.ProgressStep("verified", "Verified", "current")),
                List.of(new OnboardingViews.ActivityItem(CODE, "Greenfield Public School", "ONBOARDING_SUBMITTED", "DRAFT",
                        "SUBMITTED", "Ops Admin", PerformerType.PLATFORM_USER, Instant.now(), Map.of("notes", "Looks complete"))),
                facts, OnboardingAction.applicable(facts));
        when(managementService.findByCode(CODE)).thenReturn(Optional.of(d));
    }

    private SchoolDocumentResponse document(String name, String url, DocumentVerificationStatus status, UUID reviewer) {
        return new SchoolDocumentResponse(UUID.randomUUID(), schoolId, SchoolDocumentType.values()[0], name, null, url,
                null, null, null, null, null, status, reviewer, reviewer != null ? Instant.now() : null, null);
    }

    private MockHttpSession signIn(PlatformRole role, Set<String> permissions) {
        boolean schoolAccount = role.getScope().isSchoolBound();
        UUID ownSchool = schoolAccount ? UUID.randomUUID() : null;
        PlatformUser user = mock(PlatformUser.class);
        when(user.getId()).thenReturn(userId);
        when(user.getEmail()).thenReturn(EMAIL);
        when(user.getPlatformRole()).thenReturn(role);
        when(user.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(user.getSchoolId()).thenReturn(ownSchool);
        EffectiveAccess access = new EffectiveAccess(userId, role, role.getScope(), ownSchool,
                Set.of(role.name()), Set.of(role.name()), permissions, Set.of(), role == PlatformRole.PLATFORM_SUPER_ADMIN,
                Instant.now());
        PlatformUserDetails principal = new PlatformUserDetails(user, schoolAccount ? "greenvalley" : null, access, dbSessionId);
        when(userDetailsService.loadPrincipal(EMAIL, dbSessionId)).thenReturn(principal);
        if (schoolAccount) {
            when(tenantRegistryService.findByTenantCode("greenvalley")).thenReturn(Optional.of(
                    new com.vidya.tenant.registry.TenantRegistration(UUID.randomUUID(), "greenvalley", ownSchool,
                            "ACTIVE", "localhost", 5432, "vidya_gv", "REF_USER", "REF_PASS")));
            when(tenantAuthorizationService.canAccessTenant(userId, "greenvalley")).thenReturn(true);
        }
        when(authService.getCurrentUser()).thenReturn(PlatformUserResponse.builder()
                .id(userId).email(EMAIL).firstName("Ops").lastName("User").fullName("Ops User")
                .status(UserStatus.ACTIVE).platformRole(role).accountScope(role.getScope())
                .schoolId(ownSchool).tenantCode(schoolAccount ? "greenvalley" : null)
                .permissions(permissions).sessionId(dbSessionId).build());
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(WebSessionAttributes.USER_ID, userId);
        session.setAttribute(WebSessionAttributes.EMAIL, EMAIL);
        session.setAttribute(WebSessionAttributes.SESSION_ID, dbSessionId);
        return session;
    }
}
