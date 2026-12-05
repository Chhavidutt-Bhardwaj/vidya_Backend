package com.vidya.web;

import com.vidya.config.jackson.JacksonConfig;
import com.vidya.master.analytics.repository.PlatformDashboardRepository;
import com.vidya.master.analytics.repository.PlatformDashboardRepository.ActivityRow;
import com.vidya.master.analytics.repository.PlatformDashboardRepository.PaymentAggregateRow;
import com.vidya.master.analytics.repository.PlatformDashboardRepository.PlanCountRow;
import com.vidya.master.analytics.repository.PlatformDashboardRepository.SchoolRow;
import com.vidya.master.analytics.service.PlatformDashboardService;
import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.school.dto.SchoolResponse;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.school.service.SchoolService;
import com.vidya.master.subscription.entity.SubscriptionStatus;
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
import com.vidya.tenant.registry.TenantRegistration;
import com.vidya.tenant.registry.TenantRegistryService;
import com.vidya.web.app.AppHomeController;
import com.vidya.web.auth.WebAuthController;
import com.vidya.web.error.WebNotFoundController;
import com.vidya.web.layout.WebNavigation;
import com.vidya.web.security.WebSecurityConfig;
import com.vidya.web.security.WebSessionAttributes;
import com.vidya.web.security.WebSessionManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * Step 3.2: the Platform dashboard at {@code /app}, through the real web security chain, the real
 * {@link PlatformDashboardService} (with its method security) and the real Thymeleaf templates. Only
 * the master-database repository and transaction manager are mocked.
 */
@WebMvcTest(controllers = {WebAuthController.class, AppHomeController.class, WebNotFoundController.class})
@Import({WebSecurityConfig.class, WebSessionManager.class, WebNavigation.class, SecurityConfig.class,
        CustomAuthenticationEntryPoint.class, CustomAccessDeniedHandler.class, JacksonConfig.class,
        PlatformDashboardService.class})
@TestPropertySource(properties = "vidya.payments.gateways-live=false")
class PlatformDashboardWebTest {

    private static final String EMAIL = "ops@vidya.test";
    private static final Set<String> FULL = Set.of("DASHBOARD_READ", "SCHOOL_READ", "SUBSCRIPTION_READ",
            "PAYMENT_READ", "ONBOARDING_READ", "USER_READ");

    @Autowired private MockMvc mvc;
    @Autowired private PlatformDashboardService dashboardService;

    @MockitoBean private PlatformDashboardRepository repository;
    @MockitoBean(name = "masterTransactionManager") private PlatformTransactionManager masterTransactionManager;
    @MockitoBean private AuthService authService;
    @MockitoBean private SessionService sessionService;
    @MockitoBean private PlatformUserDetailsService userDetailsService;
    @MockitoBean private SchoolService schoolService;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private TenantRegistryService tenantRegistryService;
    @MockitoBean private TenantAuthorizationService tenantAuthorizationService;

    private UUID userId;
    private UUID dbSessionId;
    private UUID schoolId;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        dbSessionId = UUID.randomUUID();
        schoolId = UUID.randomUUID();
        when(sessionService.find(dbSessionId)).thenReturn(Optional.of(mock(UserSession.class)));
        when(sessionService.validateAndTouch(dbSessionId, userId)).thenReturn(true);
        when(tenantRegistryService.findByTenantCode("greenvalley")).thenReturn(Optional.of(
                new TenantRegistration(UUID.randomUUID(), "greenvalley", schoolId, "ACTIVE",
                        "localhost", 5432, "vidya_greenvalley", "REF_USER", "REF_PASS")));
        when(tenantAuthorizationService.canAccessTenant(userId, "greenvalley")).thenReturn(true);
        SchoolResponse school = mock(SchoolResponse.class);
        when(school.schoolName()).thenReturn("Green Valley Public School");
        when(schoolService.getSchoolById(schoolId)).thenReturn(school);
    }

    // ================================================================== access

    @Test
    @DisplayName("Super Admin gets the Platform dashboard inside the shared layout")
    void superAdminSeesDashboard() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, FULL, true);

        String html = mvc.perform(get("/app").session(session))
                .andExpect(status().isOk())
                .andExpect(view().name("app/platform-dashboard"))
                .andExpect(header().string("Content-Security-Policy",
                        org.hamcrest.Matchers.containsString("script-src 'self'")))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("id=\"vdSidebar\"", "Welcome back, Asha", "data-kpi=\"schools-total\"",
                "data-section=\"schools\"", "data-section=\"subscriptions\"", "data-section=\"revenue\"",
                "data-section=\"onboarding\"", "data-section=\"activity\"");
        assertThat(html).doesNotContain("<script>", "style=\"", "eyJ");
    }

    @Test
    @DisplayName("Platform Admin with DASHBOARD_READ but only some module permissions sees only those sections")
    void platformAdminPartialSections() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, Set.of("DASHBOARD_READ", "SCHOOL_READ"), false);

        String html = mvc.perform(get("/app").session(session))
                .andExpect(view().name("app/platform-dashboard"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("data-section=\"schools\"")
                .doesNotContain("data-section=\"revenue\"", "data-section=\"subscriptions\"",
                        "data-section=\"onboarding\"", "data-kpi=\"users\"");
    }

    @Test
    @DisplayName("School users (even with DASHBOARD_READ) get their own home page; no platform query runs")
    void schoolUserDenied() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PRINCIPAL, FULL, false);

        String html = mvc.perform(get("/app").session(session))
                .andExpect(status().isOk()).andExpect(view().name("app/home"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).doesNotContain("data-section=\"revenue\"", "data-kpi=");
        verifyNoInteractions(repository);
    }

    @Test
    @DisplayName("Platform staff without DASHBOARD_READ get the plain home page; no platform query runs")
    void platformUserWithoutPermissionDenied() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_STAFF, Set.of("SCHOOL_READ", "PAYMENT_READ"), false);

        mvc.perform(get("/app").session(session)).andExpect(view().name("app/home"));
        verifyNoInteractions(repository);
    }

    @Test
    @DisplayName("Server-side: the service itself refuses callers without the permission or platform scope")
    void methodSecurityEnforced() {
        PlatformUserDetails schoolAdmin = principal(PlatformRole.SCHOOL_ADMIN, FULL, false);
        PlatformUserDetails staff = principal(PlatformRole.PLATFORM_STAFF, Set.of("SCHOOL_READ"), false);
        PlatformUserDetails admin = principal(PlatformRole.PLATFORM_ADMIN, FULL, false);
        try {
            authenticate(schoolAdmin);
            assertThatThrownBy(() -> dashboardService.build(schoolAdmin)).isInstanceOf(AccessDeniedException.class);
            authenticate(staff);
            assertThatThrownBy(() -> dashboardService.build(staff)).isInstanceOf(AccessDeniedException.class);
            // Caller may not build the dashboard "as" someone else with more access.
            authenticate(staff);
            assertThatThrownBy(() -> dashboardService.build(admin)).isInstanceOf(AccessDeniedException.class);
            SecurityContextHolder.clearContext();
            assertThatThrownBy(() -> dashboardService.build(admin)).isInstanceOf(
                    org.springframework.security.authentication.AuthenticationCredentialsNotFoundException.class);
        } finally {
            SecurityContextHolder.clearContext();
        }
        verifyNoInteractions(repository);
    }

    @Test
    @DisplayName("A browser-supplied role or permission parameter changes nothing")
    void browserSuppliedRoleIgnored() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_STAFF, Set.of(), false);

        mvc.perform(get("/app").session(session)
                        .param("role", "PLATFORM_SUPER_ADMIN").param("permissions", "DASHBOARD_READ")
                        .header("X-Role", "PLATFORM_SUPER_ADMIN"))
                .andExpect(view().name("app/home"));
        verifyNoInteractions(repository);
    }

    // ================================================================== rendering

    @Test
    @DisplayName("Empty platform renders empty states, not errors or invented figures")
    void emptyStates() throws Exception {
        String html = dashboardHtml();

        assertThat(html).contains("No schools have been registered yet.", "No onboarding applications yet.",
                "No active or trial subscriptions yet.", "No payments have been recorded yet.",
                "No onboarding activity yet.", "data-state=\"empty\"")
                .doesNotContain("data-state=\"error\"");
    }

    @Test
    @DisplayName("Real figures render; simulated gateway money is labelled and kept out of 'collected'")
    void dataAndRevenueLabels() throws Exception {
        when(repository.countSchoolsByStatus()).thenReturn(counts(SchoolStatus.class,
                Map.of(SchoolStatus.ACTIVE, 12L, SchoolStatus.SUSPENDED, 1L)));
        when(repository.findRecentSchools(6)).thenReturn(List.of(
                new SchoolRow(UUID.randomUUID(), "Sunrise <Academy>", "SUNRISE", Instant.parse("2026-05-02T05:00:00Z"),
                        SchoolStatus.ACTIVE)));
        when(repository.countSubscriptionsByStatus()).thenReturn(counts(SubscriptionStatus.class,
                Map.of(SubscriptionStatus.ACTIVE, 10L)));
        when(repository.countSubscriptionsByPlan(PlatformDashboardServiceAccess.live())).thenReturn(List.of(
                new PlanCountRow("PRO", "Pro", 10)));
        when(repository.aggregatePayments()).thenReturn(List.of(
                new PaymentAggregateRow(PaymentStatus.SUCCESS, PaymentProvider.MANUAL, "INR", 1, new BigDecimal("25000")),
                new PaymentAggregateRow(PaymentStatus.SUCCESS, PaymentProvider.RAZORPAY, "INR", 7, new BigDecimal("700000"))));
        when(repository.countOnboardingsByStatus()).thenReturn(counts(OnboardingStatus.class,
                Map.of(OnboardingStatus.PAYMENT_PENDING, 2L)));
        when(repository.findRecentOnboardingActivity(8)).thenReturn(List.of(new ActivityRow("STATUS_CHANGED",
                "SUBMITTED", "VERIFIED", "PLATFORM_USER", Instant.now(), "Sunrise <Academy>", "ONB-1")));

        String html = dashboardHtml();

        assertThat(html).contains("Sunrise &lt;Academy&gt;").doesNotContain("Sunrise <Academy>");
        assertThat(html).contains("data-notice=\"simulated\"", "test records,\n                        not money received",
                "Collected (confirmed by staff)", "₹25,000.00", "Gateway test payments", "₹7,00,000.00",
                "7 test records, not revenue", "Simulated");
        assertThat(html).contains("Submitted → Verified", "Platform team");
        assertThat(html).contains("width=\"100\"");  // plan bar: Pro = 100%
    }

    @Test
    @DisplayName("A failing section shows an error message without technical details")
    void errorState() throws Exception {
        when(repository.aggregatePayments()).thenThrow(new IllegalStateException("password=hunter2 jdbc failure"));

        String html = dashboardHtml();

        assertThat(html).contains("data-state=\"error\"", "This section could not be loaded")
                .doesNotContain("hunter2", "jdbc failure", "IllegalStateException");
        assertThat(html).contains("data-section=\"schools\"");
    }

    // ================================================================== helpers

    private String dashboardHtml() throws Exception {
        return mvc.perform(get("/app").session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, FULL, true)))
                .andExpect(status().isOk()).andExpect(view().name("app/platform-dashboard"))
                .andReturn().getResponse().getContentAsString();
    }

    private static void authenticate(PlatformUserDetails p) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(p, null, p.getAuthorities()));
    }

    private static <E extends Enum<E>> Map<E, Long> counts(Class<E> type, Map<E, Long> values) {
        Map<E, Long> m = new EnumMap<>(type);
        m.putAll(values);
        return m;
    }

    /** Builds the DB-resolved principal (as {@code PlatformUserDetailsService} would). */
    private PlatformUserDetails principal(PlatformRole role, Set<String> permissions, boolean superUser) {
        boolean schoolAccount = role.getScope().isSchoolBound();
        PlatformUser user = mock(PlatformUser.class);
        when(user.getId()).thenReturn(userId);
        when(user.getEmail()).thenReturn(EMAIL);
        when(user.getPlatformRole()).thenReturn(role);
        when(user.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(user.getSchoolId()).thenReturn(schoolAccount ? schoolId : null);
        EffectiveAccess access = new EffectiveAccess(userId, role, role.getScope(), schoolAccount ? schoolId : null,
                Set.of(role.name()), Set.of(role.name()), permissions, Set.of(), superUser, Instant.now());
        return new PlatformUserDetails(user, schoolAccount ? "greenvalley" : null, access, dbSessionId);
    }

    private MockHttpSession signIn(PlatformRole role, Set<String> permissions, boolean superUser) {
        boolean schoolAccount = role.getScope().isSchoolBound();
        PlatformUserDetails principal = principal(role, permissions, superUser);
        when(userDetailsService.loadPrincipal(EMAIL, dbSessionId)).thenReturn(principal);
        when(authService.getCurrentUser()).thenReturn(PlatformUserResponse.builder()
                .id(userId).email(EMAIL).firstName("Asha").lastName("Rao").fullName("Asha Rao")
                .status(UserStatus.ACTIVE).platformRole(role).accountScope(role.getScope())
                .schoolId(schoolAccount ? schoolId : null).tenantCode(schoolAccount ? "greenvalley" : null)
                .permissions(permissions).sessionId(dbSessionId).build());

        MockHttpSession session = new MockHttpSession();
        session.setAttribute(WebSessionAttributes.USER_ID, userId);
        session.setAttribute(WebSessionAttributes.EMAIL, EMAIL);
        session.setAttribute(WebSessionAttributes.SESSION_ID, dbSessionId);
        return session;
    }

    /** The live-subscription states the service passes to the repository. */
    private static final class PlatformDashboardServiceAccess {
        static Set<SubscriptionStatus> live() {
            return java.util.EnumSet.of(SubscriptionStatus.ACTIVE, SubscriptionStatus.TRIAL);
        }
    }
}
