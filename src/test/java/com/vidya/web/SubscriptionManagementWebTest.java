package com.vidya.web;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.config.jackson.JacksonConfig;
import com.vidya.master.analytics.service.PlatformDashboardService;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.FeatureCategory;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.PlanTier;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.master.subscription.management.PlanManagementViews;
import com.vidya.master.subscription.management.PlanManagementViews.PlanDetail;
import com.vidya.master.subscription.management.PlanManagementViews.PlanTerms;
import com.vidya.master.subscription.management.PlanManagementViews.VersionRow;
import com.vidya.master.subscription.management.PlatformPlanManagementService;
import com.vidya.security.accessmanagement.AccessManagementViews.AuditEntry;
import com.vidya.security.config.CustomAccessDeniedHandler;
import com.vidya.security.config.CustomAuthenticationEntryPoint;
import com.vidya.security.config.SecurityConfig;
import com.vidya.security.dto.PlatformUserResponse;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.access.service.EffectiveAccess;
import com.vidya.security.jwt.JwtTokenProvider;
import com.vidya.security.service.AuthService;
import com.vidya.security.service.PlatformUserDetailsService;
import com.vidya.security.service.TenantAuthorizationService;
import com.vidya.security.session.entity.UserSession;
import com.vidya.security.session.service.SessionService;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.tenant.registry.TenantRegistryService;
import com.vidya.web.app.plans.PlanViewHelper;
import com.vidya.web.app.plans.PlanWebController;
import com.vidya.web.app.subscriptions.SubscriptionViewHelper;
import com.vidya.web.app.subscriptions.SubscriptionWebController;
import com.vidya.master.subscription.management.PlatformSubscriptionManagementService;
import com.vidya.master.subscription.management.SubscriptionManagementViews;
import com.vidya.master.subscription.management.SubscriptionManagementViews.*;
import com.vidya.master.subscription.service.SubscriptionPricing;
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
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
 * Step 3.8: School subscription pages through the real web security chain (session + CSRF), method security, the
 * real controller and Thymeleaf templates. The service is mocked; its rules and database behaviour are covered by
 * {@code SubscriptionManagementPostgresIntegrationTest}.
 */
@WebMvcTest(controllers = {SubscriptionWebController.class, WebNotFoundController.class})
@Import({WebSecurityConfig.class, WebSessionManager.class, WebNavigation.class, SecurityConfig.class,
        CustomAuthenticationEntryPoint.class, CustomAccessDeniedHandler.class, JacksonConfig.class,
        SchoolViewHelper.class, PlanViewHelper.class, SubscriptionViewHelper.class})
class SubscriptionManagementWebTest {

    private static final String EMAIL = "ops@vidya.test";
    private static final Set<String> READ = Set.of("SUBSCRIPTION_READ");
    private static final Set<String> MANAGE = Set.of("SUBSCRIPTION_READ", "SUBSCRIPTION_MANAGE");

    @Autowired private MockMvc mvc;

    @MockitoBean private PlatformSubscriptionManagementService subs;
    @MockitoBean private AuthService authService;
    @MockitoBean private SessionService sessionService;
    @MockitoBean private PlatformUserDetailsService userDetailsService;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private TenantRegistryService tenantRegistryService;
    @MockitoBean private TenantAuthorizationService tenantAuthorizationService;
    @MockitoBean private PlatformDashboardService platformDashboardService;

    private UUID userId;
    private UUID dbSessionId;
    private UUID subId;
    private UUID schoolId;
    private UUID planId;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        dbSessionId = UUID.randomUUID();
        subId = UUID.randomUUID();
        schoolId = UUID.randomUUID();
        planId = UUID.randomUUID();
        when(sessionService.find(dbSessionId)).thenReturn(Optional.of(mock(UserSession.class)));
        when(sessionService.validateAndTouch(dbSessionId, userId)).thenReturn(true);
        Map<SubscriptionStatus, Long> counts = new EnumMap<>(SubscriptionStatus.class);
        counts.put(SubscriptionStatus.ACTIVE, 2L);
        when(subs.overview()).thenReturn(new Overview(counts, 1, 0, 1, 1));
        when(subs.subscriptions(any(), any(Pageable.class))).thenAnswer(i -> new PageImpl<>(List.of(row(subId, SubscriptionStatus.ACTIVE)),
                i.getArgument(1), 1));
        when(subs.duplicates()).thenReturn(List.of(new Duplicate(school(), List.of(row(subId, SubscriptionStatus.ACTIVE),
                row(UUID.randomUUID(), SubscriptionStatus.TRIAL)))));
        when(subs.planCodes()).thenReturn(List.of("GROWTH"));
        when(subs.subscription(subId)).thenReturn(Optional.of(detail(SubscriptionStatus.ACTIVE, null, 1)));
    }

    @Test
    @DisplayName("Directory: counts, date reports, duplicates, filters and rows; read-only users see no 'New subscription'")
    void directory() throws Exception {
        String html = page(signIn(PlatformRole.PLATFORM_STAFF, READ), "/app/subscriptions?status=ACTIVE&report=PAST_END&q=x%25");
        assertThat(html).contains("data-section=\"subscription-counts\"", "data-report=\"PAST_END\"", "data-section=\"duplicates\"",
                "data-duplicate=\"SCH-1\"", "data-subscription=\"SUB-1\"", "data-flag=\"ENDING_SOON\"", "Report only")
                .doesNotContain("data-action=\"create-subscription\"");
        assertThat(page(signIn(PlatformRole.PLATFORM_ADMIN, MANAGE), "/app/subscriptions")).contains("data-action=\"create-subscription\"");
    }

    @Test
    @DisplayName("Directory: a database failure shows the error state; no rows show the empty state")
    void directoryStates() throws Exception {
        when(subs.subscriptions(any(), any(Pageable.class))).thenThrow(new DataAccessResourceFailureException("down"));
        assertThat(page(signIn(PlatformRole.PLATFORM_ADMIN, MANAGE), "/app/subscriptions")).contains("vd-state");
        when(subs.subscriptions(any(), any(Pageable.class))).thenAnswer(i -> new PageImpl<>(List.of(), i.getArgument(1), 0));
        assertThat(page(signIn(PlatformRole.PLATFORM_ADMIN, MANAGE), "/app/subscriptions?status=EXPIRED"))
                .contains("No subscriptions match these filters.");
    }

    @Test
    @DisplayName("Detail: payment codes link to the payment directory (URL-encoded) only for viewers with PAYMENT_READ")
    void paymentLinks() throws Exception {
        String withPayments = page(signIn(PlatformRole.PLATFORM_STAFF, Set.of("SUBSCRIPTION_READ", "PAYMENT_READ")), "/app/subscriptions/" + subId);
        assertThat(withPayments).contains("href=\"/app/payments?q=TXN-1\" data-field=\"payment-link\"><code>TXN-1</code></a>")
                .contains("href=\"/app/payments?q=TXN%202%26x%3D%2By\" data-field=\"payment-link\"><code>TXN 2&amp;x=+y</code></a>");
        // without PAYMENT_READ the payment directory would refuse the viewer, so the code stays plain text
        String withoutPayments = page(signIn(PlatformRole.PLATFORM_STAFF, READ), "/app/subscriptions/" + subId);
        assertThat(withoutPayments).doesNotContain("data-field=\"payment-link\"").doesNotContain("/app/payments?q=")
                .contains("<code>TXN-1</code>").contains("data-payment=\"TXN-1\"");
    }

    @Test
    @DisplayName("Detail: plan link, entitlement sources, payments, history; actions and dialogs only with SUBSCRIPTION_MANAGE")
    void detail() throws Exception {
        String read = page(signIn(PlatformRole.PLATFORM_STAFF, READ), "/app/subscriptions/" + subId);
        assertThat(read).contains("href=\"/app/plans/" + planId + "\"", "GROWTH v2", "data-field=\"source\">Plan",
                "School override", "data-payment=\"TXN-1\"", "data-section=\"subscription-history\"")
                .doesNotContain("data-action=\"CANCEL\"", "vd-sub-cancel", "data-section=\"override-form\"");
        String manage = page(signIn(PlatformRole.PLATFORM_ADMIN, MANAGE), "/app/subscriptions/" + subId);
        assertThat(manage).contains("data-action=\"CANCEL\"", "data-action=\"SUSPEND\"", "data-action=\"RENEW\"",
                "data-action=\"CHANGE_PLAN\"", "id=\"vd-sub-cancel\"", "id=\"vd-sub-renew\"", "data-section=\"override-form\"",
                "data-field=\"renewal-terms\"").doesNotContain("data-action=\"REACTIVATE\"");
        // every dialog is outside the animated cards (direct child of main)
        String main = manage.substring(manage.indexOf("<main"));
        int lastSection = main.lastIndexOf("</section>");
        assertThat(main.indexOf("id=\"vd-sub-cancel\"")).isGreaterThan(lastSection);
    }

    @Test
    @DisplayName("Detail: a suspended subscription offers reactivate only; restrictions are explained")
    void suspendedDetail() throws Exception {
        when(subs.subscription(subId)).thenReturn(Optional.of(detail(SubscriptionStatus.SUSPENDED, "Renewal opens later.", 1)));
        String html = page(signIn(PlatformRole.PLATFORM_ADMIN, MANAGE), "/app/subscriptions/" + subId);
        assertThat(html).contains("data-action=\"REACTIVATE\"", "data-field=\"renew-restriction\"")
                .doesNotContain("data-action=\"SUSPEND\"", "data-action=\"RENEW\"");
        when(subs.subscription(subId)).thenReturn(Optional.of(detail(SubscriptionStatus.ACTIVE, "dup", 2)));
        assertThat(page(signIn(PlatformRole.PLATFORM_ADMIN, MANAGE), "/app/subscriptions/" + subId))
                .contains("data-field=\"duplicates\"").doesNotContain("data-action=\"CHANGE_PLAN\"");
    }

    @Test
    @DisplayName("Read-only users cannot open change pages or post changes; unknown ids are 404")
    void readOnlyAndNotFound() throws Exception {
        MockHttpSession read = signIn(PlatformRole.PLATFORM_STAFF, READ);
        assertThat(mvc.perform(get("/app/subscriptions/new").session(read)).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(get("/app/subscriptions/" + subId + "/change-plan").session(read)).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(post("/app/subscriptions/" + subId + "/cancel").with(csrf()).session(read).param("version", "1")
                .param("reason", "x")).andReturn().getResponse().getStatus()).isEqualTo(403);
        verify(subs, never()).cancel(any(), any(), any());
        MockHttpSession admin = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        assertThat(mvc.perform(get("/app/subscriptions/not-a-uuid").session(admin)).andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mvc.perform(get("/app/subscriptions/" + UUID.randomUUID()).session(admin)).andReturn().getResponse().getStatus()).isEqualTo(404);
        // school accounts never reach the pages, even with the permission
        assertThat(mvc.perform(get("/app/subscriptions").session(signIn(PlatformRole.SCHOOL_OWNER, MANAGE)))
                .andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(get("/app/subscriptions")).andReturn().getResponse().getRedirectedUrl()).endsWith("/login");
    }

    @Test
    @DisplayName("Changes: version forwarded, refusals become messages, stale pages say so, missing version changes nothing")
    void changes() throws Exception {
        MockHttpSession admin = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        mvc.perform(post("/app/subscriptions/" + subId + "/suspend").with(csrf()).session(admin).param("version", "4").param("reason", "Unpaid"))
                .andExpect(redirectedUrl("/app/subscriptions/" + subId)).andExpect(flash().attributeExists("flashSuccess"));
        verify(subs).suspend(subId, 4L, "Unpaid");

        org.mockito.Mockito.doThrow(new BusinessException("SUBSCRIPTION_REASON", "Give a reason for cancelling."))
                .when(subs).cancel(eq(subId), anyLong(), any());
        mvc.perform(post("/app/subscriptions/" + subId + "/cancel").with(csrf()).session(admin).param("version", "4"))
                .andExpect(flash().attribute("flashError", "Give a reason for cancelling."));

        org.mockito.Mockito.doThrow(new ObjectOptimisticLockingFailureException(Object.class, subId))
                .when(subs).reactivate(eq(subId), anyLong(), any());
        mvc.perform(post("/app/subscriptions/" + subId + "/reactivate").with(csrf()).session(admin).param("version", "4"))
                .andExpect(flash().attributeExists("flashError"));

        org.mockito.Mockito.doThrow(new InvalidStateTransitionException("SchoolSubscription", "CANCELLED", "SUSPENDED"))
                .when(subs).suspend(eq(subId), eq(5L), any());
        mvc.perform(post("/app/subscriptions/" + subId + "/suspend").with(csrf()).session(admin).param("version", "5").param("reason", "x"))
                .andExpect(flash().attributeExists("flashError"));

        mvc.perform(post("/app/subscriptions/" + subId + "/renew").with(csrf()).session(admin).param("reason", "x"))
                .andExpect(flash().attributeExists("flashError"));
        mvc.perform(post("/app/subscriptions/" + subId + "/renew").with(csrf()).session(admin).param("version", "4").param("discount", "abc"))
                .andExpect(flash().attributeExists("flashError"));
        verify(subs, never()).renew(any(), any(), any(), any());

        UUID renewed = UUID.randomUUID();
        when(subs.renew(subId, 4L, new BigDecimal("10.50"), "Loyal")).thenReturn(renewed);
        mvc.perform(post("/app/subscriptions/" + subId + "/renew").with(csrf()).session(admin).param("version", "4")
                .param("discount", "10.50").param("discountReason", "Loyal")).andExpect(redirectedUrl("/app/subscriptions/" + renewed));
    }

    @Test
    @DisplayName("New subscription: school lookup, eligible plans, server-side preview and confirmation dialog; blocked schools are explained")
    void newSubscription() throws Exception {
        MockHttpSession admin = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        PlanOption option = new PlanOption(planId, "GROWTH", 2, "Growth", PlanTier.PRO, BillingCycle.MONTHLY, new BigDecimal("1000.00"), "INR", 14, false);
        when(subs.subscribeContext("SCH-1")).thenReturn(Optional.of(new SubscribeContext(school(), List.of(option), List.of())));
        when(subs.subscribeContext("NOPE")).thenReturn(Optional.empty());
        assertThat(page(admin, "/app/subscriptions/new?school=NOPE")).contains("data-field=\"school-error\"");
        assertThat(page(admin, "/app/subscriptions/new?school=SCH-1")).contains("data-plan=\"GROWTH-v2\"").doesNotContain("data-section=\"preview\"");

        SubscriptionPricing.Quote quote = new SubscriptionPricing.Quote(BillingCycle.MONTHLY, "INR", new BigDecimal("1000.00"), BigDecimal.ZERO.setScale(2),
                new BigDecimal("1000.00"), new BigDecimal("100.00"), "Pilot", new BigDecimal("900.00"), SubscriptionPricing.GST_RATE,
                new BigDecimal("162.00"), new BigDecimal("1062.00"), List.of());
        when(subs.preview(eq(schoolId), any())).thenReturn(new Preview(option, quote, false, null, LocalDate.now(), LocalDate.now().plusMonths(1)));
        String review = page(admin, "/app/subscriptions/new?school=SCH-1&review=1&plan=" + planId + "&discount=100&discountReason=Pilot");
        assertThat(review).contains("data-field=\"preview-total\">INR 1,062.00", "id=\"vd-sub-confirm\"", "form=\"vd-sub-confirm-form\"");
        assertThat(page(admin, "/app/subscriptions/new?school=SCH-1&review=1&plan=" + planId + "&discount=1,0.0.0"))
                .contains("data-field=\"form-error\"");

        when(subs.subscribeContext("SCH-1")).thenReturn(Optional.of(new SubscribeContext(school(), List.of(option),
                List.of(row(subId, SubscriptionStatus.ACTIVE)))));
        assertThat(page(admin, "/app/subscriptions/new?school=SCH-1")).contains("data-field=\"blocked\"").doesNotContain("data-section=\"plan-choice\"");

        UUID created = UUID.randomUUID();
        when(subs.create(eq(schoolId), any())).thenReturn(created);
        mvc.perform(post("/app/subscriptions").with(csrf()).session(admin).param("schoolId", schoolId.toString()).param("school", "SCH-1")
                .param("plan", planId.toString())).andExpect(redirectedUrl("/app/subscriptions/" + created));
        ArgumentCaptor<SubscribeCommand> cmd = ArgumentCaptor.forClass(SubscribeCommand.class);
        verify(subs).create(eq(schoolId), cmd.capture());
        assertThat(cmd.getValue().planId()).isEqualTo(planId);
    }

    // ------------------------------------------------------------------ fixtures

    private SchoolRef school() {
        return new SchoolRef(schoolId, "SCH-1", "Green Valley", "ACTIVE");
    }

    private Row row(UUID id, SubscriptionStatus status) {
        return new Row(id, "SUB-1", schoolId, "SCH-1", "Green Valley", planId, "GROWTH", 2, status, BillingCycle.MONTHLY,
                new BigDecimal("1180.00"), "INR", LocalDate.now().minusDays(20), LocalDate.now().plusDays(10), null, true,
                false, false, true);
    }

    private SubscriptionDetail detail(SubscriptionStatus status, String renewRestriction, int currentCount) {
        SubscriptionPricing.Quote quote = renewRestriction == null ? new SubscriptionPricing.Quote(BillingCycle.MONTHLY, "INR",
                new BigDecimal("1000.00"), BigDecimal.ZERO.setScale(2), new BigDecimal("1000.00"), BigDecimal.ZERO.setScale(2), null,
                new BigDecimal("1000.00"), SubscriptionPricing.GST_RATE, new BigDecimal("180.00"), new BigDecimal("1180.00"), List.of()) : null;
        return new SubscriptionDetail(subId, "SUB-1", 4, school(), planId, "GROWTH", 2, "Growth", PlanStatus.DEPRECATED, false,
                status, BillingCycle.MONTHLY, new BigDecimal("1000.00"), BigDecimal.ZERO, null, new BigDecimal("180.00"),
                new BigDecimal("1180.00"), "INR", LocalDate.now().minusDays(20), LocalDate.now().plusDays(10), null, true,
                Instant.now(), "Ops User", Instant.now(), false, false, true,
                List.of(new EntitlementGroup("STUDENT_MANAGEMENT", List.of(
                        new EntitlementLine("STUDENTS", "Students", true, true, null, true, null, Source.PLAN),
                        new EntitlementLine("FEES", "Fees", true, false, null, true, 5, Source.OVERRIDE)))),
                List.of(new OverrideLine("FEES", "Fees", true, true, 5, null, "Trial", "Ops User", Instant.now())),
                List.of(new FeatureOption("FEES", "Fees", "FINANCE", true)),
                List.of(new PaymentLine("TXN-1", new BigDecimal("1180.00"), "INR", com.vidya.master.payment.entity.PaymentStatus.SUCCESS,
                                "MANUAL", null, Instant.now(), Instant.now()),
                        // an awkward code proves the link's query value is URL-encoded
                        new PaymentLine("TXN 2&x=+y", new BigDecimal("10.00"), "INR", com.vidya.master.payment.entity.PaymentStatus.FAILED,
                                "MANUAL", null, Instant.now(), null)),
                List.of(new AuditEntry("CREATE", "Ops User", Instant.now(), Map.of("code", "SUB-1"))),
                List.of(row(subId, status)), currentCount, renewRestriction,
                renewRestriction == null ? LocalDate.now().plusDays(10) : null, quote);
    }

    private String page(MockHttpSession session, String path) throws Exception {
        MvcResult r = mvc.perform(get(path).session(session)).andReturn();
        assertThat(r.getResponse().getStatus()).as(path).isEqualTo(200);
        return r.getResponse().getContentAsString();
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
        EffectiveAccess ea = new EffectiveAccess(userId, role, role.getScope(), ownSchool, Set.of(role.name()),
                Set.of(role.name()), new HashSet<>(permissions), Set.of(), role == PlatformRole.PLATFORM_SUPER_ADMIN, Instant.now());
        PlatformUserDetails principal = new PlatformUserDetails(user, schoolAccount ? "greenvalley" : null, ea, dbSessionId);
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
