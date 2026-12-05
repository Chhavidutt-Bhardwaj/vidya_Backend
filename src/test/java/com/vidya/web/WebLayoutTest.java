package com.vidya.web;

import com.vidya.config.jackson.JacksonConfig;
import com.vidya.master.analytics.dto.PlatformDashboard;
import com.vidya.master.analytics.service.PlatformDashboardService;
import com.vidya.master.school.dto.SchoolResponse;
import com.vidya.master.school.service.SchoolService;
import com.vidya.security.access.AccessScope;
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
import com.vidya.security.session.entity.UserSession;
import com.vidya.security.session.service.ClientInfo;
import com.vidya.security.session.service.SessionService;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.security.service.TenantAuthorizationService;
import com.vidya.tenant.registry.TenantRegistration;
import com.vidya.tenant.registry.TenantRegistryService;
import com.vidya.web.app.AppHomeController;
import com.vidya.web.auth.WebAuthController;
import com.vidya.web.error.WebNotFoundController;
import com.vidya.web.layout.AppShell;
import com.vidya.web.layout.WebNavigation;
import com.vidya.web.security.WebSecurityConfig;
import com.vidya.web.security.WebSessionAttributes;
import com.vidya.web.security.WebSessionManager;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * Step 3.1: the shared layout (sidebar, top bar, profile menu, page header), permission-driven menu
 * and web error pages. Loads both real security chains, the real web controllers, advices and
 * Thymeleaf; only database-backed services are mocked.
 */
@WebMvcTest(controllers = {WebAuthController.class, AppHomeController.class, WebNotFoundController.class,
        WebPageController.class})
@Import({WebSecurityConfig.class, WebSessionManager.class, WebNavigation.class, SecurityConfig.class,
        CustomAuthenticationEntryPoint.class, CustomAccessDeniedHandler.class, JacksonConfig.class})
class WebLayoutTest {

    private static final String EMAIL = "asha.rao@greenvalley.edu";

    @Autowired private MockMvc mvc;

    @MockitoBean private AuthService authService;
    @MockitoBean private SessionService sessionService;
    @MockitoBean private PlatformUserDetailsService userDetailsService;
    @MockitoBean private SchoolService schoolService;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private TenantRegistryService tenantRegistryService;
    @MockitoBean private TenantAuthorizationService tenantAuthorizationService;
    @MockitoBean private PlatformDashboardService platformDashboardService;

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
        when(platformDashboardService.build(any())).thenReturn(new PlatformDashboard("Today", "Summary", List.of(),
                null, null, null, null, null));
    }

    // ================================================================== access

    @Test
    @DisplayName("Anonymous users are redirected to login, for /app and for any /app/... path")
    void anonymousRedirectedToLogin() throws Exception {
        mvc.perform(get("/app")).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login"));
        mvc.perform(get("/app/students")).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login"));
        verify(authService, never()).getCurrentUser();
    }

    @Test
    @DisplayName("Signed-in user gets the full shared layout: top bar, sidebar, profile menu, page header")
    void layoutRenders() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PRINCIPAL, Set.of("DASHBOARD_READ"), false);

        mvc.perform(get("/app").session(session))
                .andExpect(status().isOk())
                .andExpect(view().name("app/home"))
                .andExpect(content().string(allOf(
                        containsString("class=\"vd-topbar\""),
                        containsString("id=\"vdSidebar\""),
                        containsString("Green Valley Public School"),       // workspace name (school)
                        containsString("School Workspace"),
                        containsString("Asha Rao"),                         // display name
                        containsString(">AR<"),                             // avatar initials
                        containsString("Principal"),                        // role
                        containsString("Welcome, Asha"),
                        containsString("aria-label=\"Breadcrumb\""),
                        containsString("data-nav=\"home\""),
                        containsString("aria-current=\"page\""))))
                // Scripts only from files: no inline script, no CDN
                .andExpect(content().string(containsString("/vendor/bootstrap-5.3.8/js/bootstrap.bundle.min.js")))
                .andExpect(content().string(containsString("/assets/js/app-shell.js")))
                .andExpect(content().string(not(containsString("<script>"))))
                .andExpect(content().string(not(containsString("cdn."))))
                .andExpect(content().string(not(containsString("style=\""))))
                .andExpect(header().string("Content-Security-Policy", containsString("script-src 'self'")));
    }

    @Test
    @DisplayName("Logout forms in the layout carry the CSRF token; no token or session id is in the page")
    void logoutFormsHaveCsrf() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PRINCIPAL, Set.of(), false);

        String html = mvc.perform(get("/app").session(session)).andReturn().getResponse().getContentAsString();

        assertThat(html.split("action=\"/logout\"", -1)).hasSize(3);       // sidebar + profile menu
        assertThat(html.split("name=\"_csrf\"", -1)).hasSize(3);
        assertThat(html).doesNotContain(dbSessionId.toString()).doesNotContain("Bearer").doesNotContain("jwt");
    }

    @Test
    @DisplayName("Logout still works with CSRF, and is rejected without it")
    void logoutStillWorks() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PRINCIPAL, Set.of(), false);

        mvc.perform(post("/logout").session(session))
                .andExpect(redirectedUrl("/login?expired"));
        verify(authService, never()).logout(isNull(), any(ClientInfo.class), any());

        mvc.perform(post("/logout").session(session).with(csrf()))
                .andExpect(redirectedUrl("/login?logout"));
        verify(authService).logout(isNull(), any(ClientInfo.class), any());
        assertThat(session.isInvalid()).isTrue();
    }

    // ================================================================== permission-driven menu

    @Test
    @DisplayName("Menu shows only the modules the user's DB permissions allow")
    void menuFollowsPermissions() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PRINCIPAL, Set.of("STUDENT_READ", "FEE_READ"), false);

        mvc.perform(get("/app").session(session))
                .andExpect(content().string(allOf(
                        containsString("data-nav=\"students\""),
                        containsString("data-nav=\"fees\""),
                        containsString("data-section=\"School\""))))
                .andExpect(content().string(allOf(
                        not(containsString("data-nav=\"staff\"")),
                        not(containsString("data-nav=\"attendance\"")),
                        not(containsString("data-nav=\"exams\"")),
                        not(containsString("data-nav=\"school\"")),
                        not(containsString("data-nav=\"subscriptions\"")),
                        not(containsString("data-section=\"Platform\"")))));
    }

    @Test
    @DisplayName("A user without module permissions sees only Home (empty sections are dropped)")
    void noPermissionsOnlyHome() throws Exception {
        MockHttpSession session = signIn(PlatformRole.TEACHER, Set.of(), false);

        String html = mvc.perform(get("/app").session(session)).andReturn().getResponse().getContentAsString();

        assertThat(html).contains("data-nav=\"home\"").doesNotContain("data-section=\"School\"")
                .doesNotContain("data-nav=\"students\"");
    }

    @Test
    @DisplayName("Modules without a screen yet are shown as disabled 'Soon' entries with no link")
    void unbuiltModulesHaveNoRoute() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PRINCIPAL, Set.of("STUDENT_READ"), false);

        String html = mvc.perform(get("/app").session(session)).andReturn().getResponse().getContentAsString();

        assertThat(html).contains("aria-disabled=\"true\"").contains(">Soon<")
                .doesNotContain("href=\"/app/students\"");
    }

    @Test
    @DisplayName("Platform account: platform modules by permission; school modules are not shown")
    void platformAccountMenu() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN,
                Set.of("SUBSCRIPTION_MANAGE", "STUDENT_READ"), false);

        String html = mvc.perform(get("/app").session(session)).andReturn().getResponse().getContentAsString();

        assertThat(html).contains("data-nav=\"subscriptions\"").contains("Platform Administration")
                .doesNotContain("data-nav=\"access\"")
                .doesNotContain("data-nav=\"students\"");
    }

    @Test
    @DisplayName("Super user (grant-all role) sees every module of its workspace")
    void superUserMenu() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, Set.of(), true);

        String html = mvc.perform(get("/app").session(session)).andReturn().getResponse().getContentAsString();

        assertThat(html).contains("data-nav=\"subscriptions\"", "data-nav=\"access\"", "data-nav=\"community\"");
    }

    @Nested
    @DisplayName("WebNavigation (unit)")
    class NavigationUnit {
        private final WebNavigation navigation = new WebNavigation();

        @Test
        void nullUserSeesNothing() {
            assertThat(navigation.visibleFor(null)).isEmpty();
        }

        @Test
        void everyModuleEntryNeedsAPermissionAndOnlyBuiltScreensHaveARoute() {
            java.util.Map<String, String> built = java.util.Map.of(WebNavigation.HOME, "/app", "schools", "/app/schools",
                    "onboarding", "/app/onboarding", "users", "/app/users", "access", "/app/access",
                    "subscriptions", "/app/plans", "school-subscriptions", "/app/subscriptions", "payments", "/app/payments");
            navigation.all().stream().flatMap(s -> s.items().stream()).forEach(item -> {
                if (!item.key().equals(WebNavigation.HOME)) {
                    assertThat(item.permission()).as(item.key()).isNotBlank();
                }
                assertThat(item.href()).as(item.key() + " route").isEqualTo(built.get(item.key()));
            });
        }

        @Test
        void initialsAndLabels() {
            assertThat(AppShell.initials("Asha Rao", "x@y.z")).isEqualTo("AR");
            assertThat(AppShell.initials("  ", "x@y.z")).isEqualTo("X");
            assertThat(AppShell.roleLabel(PlatformRole.SCHOOL_ADMIN)).isEqualTo("School Admin");
            assertThat(AppShell.workspaceType(AccessScope.PLATFORM)).isEqualTo("Platform Administration");
        }
    }

    // ================================================================== error pages

    @Test
    @DisplayName("404: unknown /app page renders the friendly page with status 404")
    void notFoundPage() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PRINCIPAL, Set.of(), false);

        mvc.perform(get("/app/does-not-exist").session(session).accept(MediaType.TEXT_HTML))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(allOf(containsString("Page not found"), containsString("Go to home"),
                        not(containsString("Exception")), not(containsString("\"success\"")))));
    }

    @Test
    @DisplayName("500: unexpected error renders the friendly page with a reference id and no internals")
    void serverErrorPage() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PRINCIPAL, Set.of(), false);
        when(authService.getCurrentUser()).thenThrow(
                new IllegalStateException("SELECT * FROM platform_user WHERE password_hash = 'secret'"));

        mvc.perform(get("/app").session(session))
                .andExpect(status().isInternalServerError())
                .andExpect(view().name("error/500"))
                .andExpect(content().string(allOf(containsString("Something went wrong"),
                        not(containsString("SELECT")), not(containsString("secret")),
                        not(containsString("IllegalStateException")), not(containsString("at com.vidya")),
                        not(containsString(dbSessionId.toString())))));
    }

    @Test
    @DisplayName("403: access denied in a web page renders the friendly page with status 403")
    void forbiddenPage() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PRINCIPAL, Set.of(), false);
        when(authService.getCurrentUser()).thenThrow(new AccessDeniedException("Missing permission STUDENT_READ"));

        mvc.perform(get("/app").session(session))
                .andExpect(status().isForbidden())
                .andExpect(view().name("error/403"))
                .andExpect(content().string(allOf(containsString("Access denied"),
                        not(containsString("STUDENT_READ")), not(containsString("Missing permission")))));
    }

    @Test
    @DisplayName("Container error dispatch (/error) of a web page is handled by the web chain: HTML 403, not API JSON 401")
    void errorDispatchHandledByWebChain() throws Exception {
        // (The MockMvc slice has no DispatcherServlet bean, so Boot's error-template resolver is absent
        // here; that error/403.html is rendered on /error is verified against the running app.)
        mvc.perform(errorDispatch("/app/reports"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML));

        // The same error dispatch for an API path still goes to the unchanged API chain (JWT required)
        mvc.perform(errorDispatch("/api/v1/students"))
                .andExpect(status().isUnauthorized());
    }

    private static org.springframework.test.web.servlet.RequestBuilder errorDispatch(String originalUri) {
        return get("/error").accept(MediaType.TEXT_HTML).with(request -> {
            request.setDispatcherType(DispatcherType.ERROR);
            request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 403);
            request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, originalUri);
            return request;
        });
    }

    @Test
    @DisplayName("Only error dispatches of web pages join the web chain; API errors stay with the API chain")
    void errorDispatchMatcher() {
        assertThat(isWebError("/app/reports")).isTrue();
        assertThat(isWebError("/app")).isTrue();
        assertThat(isWebError("/login")).isTrue();
        assertThat(isWebError("/api/v1/students")).isFalse();
        assertThat(isWebError("/application")).isFalse();
        MockHttpServletRequest normal = new MockHttpServletRequest("GET", "/error");
        normal.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/app/x");
        assertThat(WebSecurityConfig.isWebPageErrorDispatch(normal)).as("REQUEST dispatch").isFalse();
    }

    // ================================================================== helpers

    private static boolean isWebError(String originalUri) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
        request.setDispatcherType(DispatcherType.ERROR);
        request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, originalUri);
        return WebSecurityConfig.isWebPageErrorDispatch(request);
    }

    /**
     * Signs in a user of the given account type whose DB-resolved access holds {@code permissions}
     * (or every permission when {@code superUser}).
     */
    private MockHttpSession signIn(PlatformRole role, Set<String> permissions, boolean superUser) {
        boolean schoolAccount = role.getScope().isSchoolBound();
        PlatformUser user = mock(PlatformUser.class);
        when(user.getId()).thenReturn(userId);
        when(user.getEmail()).thenReturn(EMAIL);
        when(user.getPlatformRole()).thenReturn(role);
        when(user.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(user.getSchoolId()).thenReturn(schoolAccount ? schoolId : null);
        EffectiveAccess access = new EffectiveAccess(userId, role, role.getScope(), schoolAccount ? schoolId : null,
                Set.of(role.name()), Set.of(role.name()), permissions, Set.of(), superUser, Instant.now());
        PlatformUserDetails principal = new PlatformUserDetails(user, schoolAccount ? "greenvalley" : null,
                access, dbSessionId);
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
}
