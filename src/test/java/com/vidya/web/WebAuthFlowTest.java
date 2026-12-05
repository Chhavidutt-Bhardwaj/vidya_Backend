package com.vidya.web;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.UnauthorizedException;
import com.vidya.common.api.ApiResponseCode;
import com.vidya.config.jackson.JacksonConfig;
import com.vidya.security.access.AccessScope;
import com.vidya.security.config.CustomAccessDeniedHandler;
import com.vidya.security.config.CustomAuthenticationEntryPoint;
import com.vidya.security.config.SecurityConfig;
import com.vidya.security.dto.AuthResponse;
import com.vidya.security.dto.LoginRequest;
import com.vidya.security.dto.PlatformUserResponse;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.jwt.JwtTokenProvider;
import com.vidya.security.service.AuthService;
import com.vidya.security.service.PlatformUserDetailsService;
import com.vidya.security.service.TenantAuthorizationService;
import com.vidya.security.session.entity.UserSession;
import com.vidya.security.session.service.ClientInfo;
import com.vidya.security.session.service.SessionService;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.tenant.registry.TenantRegistration;
import com.vidya.tenant.registry.TenantRegistryService;
import com.vidya.web.app.AppHomeController;
import com.vidya.web.layout.WebNavigation;
import com.vidya.web.auth.WebAuthController;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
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
 * Step 2: web login/logout on the separate web security chain.
 *
 * <p>Loads BOTH real security chains (the new web chain and the unchanged API {@link SecurityConfig})
 * with the real controllers and Thymeleaf; only services that touch the database are mocked.
 */
@WebMvcTest(controllers = {WebAuthController.class, AppHomeController.class, WebPageController.class})
@Import({WebSecurityConfig.class, WebSessionManager.class, WebNavigation.class, SecurityConfig.class,
        CustomAuthenticationEntryPoint.class, CustomAccessDeniedHandler.class, JacksonConfig.class})
class WebAuthFlowTest {

    private static final String EMAIL = "principal@greenvalley.edu";
    private static final String PASSWORD = "Secret@123";

    @Autowired
    private MockMvc mvc;

    @MockitoBean private AuthService authService;
    @MockitoBean private SessionService sessionService;
    @MockitoBean private PlatformUserDetailsService userDetailsService;
    // Needed by the existing API filters (JwtAuthenticationFilter, TenantResolutionFilter)
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private TenantRegistryService tenantRegistryService;
    @MockitoBean private TenantAuthorizationService tenantAuthorizationService;
    @MockitoBean private com.vidya.master.analytics.service.PlatformDashboardService platformDashboardService;

    private UUID userId;
    private UUID dbSessionId;
    private PlatformUserResponse userResponse;
    private UserSession dbSessionRow;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        dbSessionId = UUID.randomUUID();
        userResponse = PlatformUserResponse.builder()
                .id(userId).email(EMAIL).firstName("Asha").lastName("Rao").fullName("Asha Rao")
                .status(UserStatus.ACTIVE).platformRole(PlatformRole.PRINCIPAL)
                .accountScope(AccessScope.SCHOOL).tenantCode("greenvalley")
                .permissions(Set.of("DASHBOARD_READ", "FEE_READ"))
                .sessionId(dbSessionId).build();
        dbSessionRow = mock(UserSession.class);
        when(sessionService.find(dbSessionId)).thenReturn(Optional.of(dbSessionRow));

        // The school's tenant: /app pages get tenant context exactly like the API does.
        when(tenantRegistryService.findByTenantCode("greenvalley")).thenReturn(Optional.of(tenant("ACTIVE")));
        when(tenantAuthorizationService.canAccessTenant(userId, "greenvalley")).thenReturn(true);
    }

    // ------------------------------------------------------------------ login page

    @Test
    @DisplayName("GET /login renders the Thymeleaf login page with a CSRF field and strict CSP")
    void loginPageRenders() throws Exception {
        mvc.perform(get("/login"))
                .andExpect(status().isOk())
                .andExpect(view().name("auth/login"))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(containsString("/vendor/bootstrap-5.3.8/css/bootstrap.min.css")))
                .andExpect(header().string("Content-Security-Policy", containsString("script-src 'self'")))
                .andExpect(header().string("X-Frame-Options", "DENY"));
    }

    @Test
    @DisplayName("Static UI files are public")
    void staticFilesArePublic() throws Exception {
        mvc.perform(get("/assets/css/vidya-app.css")).andExpect(status().isOk());
        mvc.perform(get("/vendor/bootstrap-5.3.8/css/bootstrap.min.css")).andExpect(status().isOk());
        mvc.perform(get("/assets/js/login.js")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("/app without a session redirects to the login page")
    void appRequiresLogin() throws Exception {
        mvc.perform(get("/app"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
    }

    // ------------------------------------------------------------------ login

    @Test
    @DisplayName("POST /login without CSRF token is rejected and AuthService is never called")
    void loginRequiresCsrf() throws Exception {
        mvc.perform(post("/login").param("email", EMAIL).param("password", PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?expired"));
        verify(authService, never()).login(any(LoginRequest.class), any(ClientInfo.class), any());
    }

    @Test
    @DisplayName("Invalid form input is caught by validation before AuthService")
    void loginValidatesInput() throws Exception {
        mvc.perform(post("/login").with(csrf()).param("email", "not-an-email").param("password", ""))
                .andExpect(status().isOk())
                .andExpect(view().name("auth/login"))
                .andExpect(content().string(containsString("Email must be valid")))
                .andExpect(content().string(containsString("Password is required")));
        verify(authService, never()).login(any(LoginRequest.class), any(ClientInfo.class), any());
    }

    @Test
    @DisplayName("Wrong password shows a generic error and creates no web session")
    void loginWrongPassword() throws Exception {
        when(authService.login(any(LoginRequest.class), any(ClientInfo.class), any()))
                .thenThrow(new UnauthorizedException("Invalid email or password"));

        MvcResult result = mvc.perform(post("/login").with(csrf()).param("email", EMAIL).param("password", "bad"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Invalid email or password.")))
                .andExpect(content().string(not(containsString("value=\"bad\""))))
                .andReturn();
        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        assertThat(session == null || session.getAttribute(WebSessionAttributes.SESSION_ID) == null).isTrue();
    }

    @Test
    @DisplayName("Locked account message from AuthService is shown")
    void loginLockedAccount() throws Exception {
        when(authService.login(any(LoginRequest.class), any(ClientInfo.class), any()))
                .thenThrow(new BusinessException(ApiResponseCode.FORBIDDEN,
                        "Account is temporarily locked due to consecutive failed attempts. Please try again later."));

        mvc.perform(post("/login").with(csrf()).param("email", EMAIL).param("password", PASSWORD))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("temporarily locked")));
    }

    @Test
    @DisplayName("Successful login: new HTTP session explicitly linked to the user_session row, no tokens kept")
    void loginSuccessBindsSession() throws Exception {
        stubSuccessfulLogin();
        MockHttpSession preLogin = new MockHttpSession();

        MvcResult result = mvc.perform(post("/login").session(preLogin).with(csrf())
                        .param("email", "  " + EMAIL + "  ").param("password", PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/app"))
                .andReturn();

        // Email was trimmed before validation and passed to the existing AuthService
        verify(authService).login(argThat(r -> EMAIL.equals(r.getEmail()) && PASSWORD.equals(r.getPassword())),
                any(ClientInfo.class), any());

        // Session fixation: the pre-login session is destroyed, a new one is created
        assertThat(preLogin.isInvalid()).isTrue();
        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        assertThat(session).isNotNull();
        assertThat(session).isNotSameAs(preLogin);

        // Explicit link HTTP session -> user_session row
        assertThat(session.getAttribute(WebSessionAttributes.SESSION_ID)).isEqualTo(dbSessionId);
        assertThat(session.getAttribute(WebSessionAttributes.USER_ID)).isEqualTo(userId);
        assertThat(session.getAttribute(WebSessionAttributes.EMAIL)).isEqualTo(EMAIL);
        assertThat(session.getMaxInactiveInterval()).isEqualTo(3600);

        // user_session.expires_at is cut from 7 days to the web idle timeout (+5 min margin)
        verify(sessionService).markRefreshed(eq(dbSessionRow), argThat(expiry ->
                expiry.isAfter(Instant.now().plusSeconds(3600))
                        && expiry.isBefore(Instant.now().plusSeconds(3600 + 400))));

        // No JWT stored anywhere in the session
        for (String name : java.util.Collections.list(session.getAttributeNames())) {
            Object value = session.getAttribute(name);
            assertThat(String.valueOf(value)).doesNotContain("jwt-access").doesNotContain("jwt-refresh");
        }
    }

    @Test
    @DisplayName("After login the user goes back to the /app page they first asked for")
    void loginReturnsToRequestedPage() throws Exception {
        MvcResult first = mvc.perform(get("/app").queryParam("tab", "profile"))
                .andExpect(status().is3xxRedirection()).andReturn();
        MockHttpSession session = (MockHttpSession) first.getRequest().getSession();

        stubSuccessfulLogin();
        mvc.perform(post("/login").session(session).with(csrf()).param("email", EMAIL).param("password", PASSWORD))
                .andExpect(redirectedUrl("/app?tab=profile"));
    }

    // ------------------------------------------------------------------ authenticated pages

    @Test
    @DisplayName("GET /app with a valid web session shows the home page")
    void homePageWithSession() throws Exception {
        MockHttpSession session = signedInSession();
        stubActiveSession();
        when(authService.getCurrentUser()).thenReturn(userResponse);

        mvc.perform(get("/app").session(session))
                .andExpect(status().isOk())
                .andExpect(view().name("app/home"))
                .andExpect(content().string(containsString("Welcome, Asha")))
                .andExpect(content().string(containsString("Principal")))
                .andExpect(content().string(containsString("School Workspace")))
                .andExpect(content().string(containsString("name=\"_csrf\"")));
        verify(sessionService).validateAndTouch(dbSessionId, userId);
    }

    @Test
    @DisplayName("Session id stays the same across signed-in requests (rotated only at login)")
    void sessionIdIsStableAfterLogin() throws Exception {
        MockHttpSession session = signedInSession();
        String idBefore = session.getId();
        stubActiveSession();
        when(authService.getCurrentUser()).thenReturn(userResponse);

        mvc.perform(get("/app").session(session)).andExpect(status().isOk());
        mvc.perform(get("/app").session(session)).andExpect(status().isOk());

        assertThat(session.getId()).isEqualTo(idBefore);
    }

    @Test
    @DisplayName("GET /login while signed in redirects to /app")
    void loginPageWhenSignedIn() throws Exception {
        MockHttpSession session = signedInSession();
        stubActiveSession();
        mvc.perform(get("/login").session(session)).andExpect(redirectedUrl("/app"));
    }

    @Test
    @DisplayName("user_session revoked elsewhere: HTTP session is destroyed and user sent to login")
    void revokedDatabaseSessionEndsWebSession() throws Exception {
        MockHttpSession session = signedInSession();
        when(sessionService.validateAndTouch(dbSessionId, userId)).thenReturn(false);

        mvc.perform(get("/app").session(session))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?expired"));
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    @DisplayName("Locked account: an existing web session stops working")
    void lockedAccountEndsWebSession() throws Exception {
        MockHttpSession session = signedInSession();
        when(sessionService.validateAndTouch(dbSessionId, userId)).thenReturn(true);
        PlatformUserDetails suspended = principal(UserStatus.SUSPENDED);
        when(userDetailsService.loadPrincipal(EMAIL, dbSessionId)).thenReturn(suspended);

        mvc.perform(get("/app").session(session)).andExpect(redirectedUrl("/login?expired"));
        assertThat(session.isInvalid()).isTrue();
    }

    // ------------------------------------------------------------------ logout

    @Test
    @DisplayName("Logout ends the linked user_session via AuthService and destroys the HTTP session")
    void logoutEndsBothSessions() throws Exception {
        MockHttpSession session = signedInSession();
        stubActiveSession();

        mvc.perform(post("/logout").session(session).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?logout"));

        // AuthService.logout(null, ...) ends the session whose id is on the current principal
        verify(authService).logout(isNull(), any(ClientInfo.class), any());
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    @DisplayName("Logout still works when the school's tenant is suspended (login/logout are tenant-exempt)")
    void logoutWorksForSuspendedTenant() throws Exception {
        when(tenantRegistryService.findByTenantCode("greenvalley")).thenReturn(Optional.of(tenant("SUSPENDED")));
        MockHttpSession session = signedInSession();
        stubActiveSession();

        mvc.perform(post("/logout").session(session).with(csrf()))
                .andExpect(redirectedUrl("/login?logout"));
        verify(authService).logout(isNull(), any(ClientInfo.class), any());
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    @DisplayName("Logout without CSRF token is rejected")
    void logoutRequiresCsrf() throws Exception {
        MockHttpSession session = signedInSession();
        stubActiveSession();
        mvc.perform(post("/logout").session(session)).andExpect(redirectedUrl("/login?expired"));
        verify(authService, never()).logout(any(), any(ClientInfo.class), any());
    }

    // ------------------------------------------------------------------ API chain unchanged

    @Test
    @DisplayName("API ignores the web session cookie: /api still needs a bearer token (JSON 401)")
    void apiDoesNotAcceptWebSession() throws Exception {
        MockHttpSession session = signedInSession();
        stubActiveSession();

        mvc.perform(get("/api/v1/auth/me").session(session))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/json"));
        verify(sessionService, never()).validateAndTouch(any(), any());
    }

    @Test
    @DisplayName("API login endpoint is still public and needs no CSRF token")
    void apiLoginStillCsrfFree() throws Exception {
        // No AuthController in this slice, so 404 means security let it through (not 401/403).
        mvc.perform(post("/api/v1/auth/login").contentType("application/json").content("{}"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Public landing page still works")
    void landingPageStillPublic() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk()).andExpect(view().name("index"));
    }

    // ------------------------------------------------------------------ helpers

    private static TenantRegistration tenant(String status) {
        return new TenantRegistration(UUID.randomUUID(), "greenvalley", UUID.randomUUID(), status,
                "localhost", 5432, "vidya_greenvalley", "REF_USER", "REF_PASS");
    }

    private void stubSuccessfulLogin() {
        when(authService.login(any(LoginRequest.class), any(ClientInfo.class), any()))
                .thenReturn(AuthResponse.builder()
                        .accessToken("jwt-access").refreshToken("jwt-refresh")
                        .tokenType("Bearer").expiresIn(1800).user(userResponse).build());
    }

    private MockHttpSession signedInSession() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(WebSessionAttributes.USER_ID, userId);
        session.setAttribute(WebSessionAttributes.EMAIL, EMAIL);
        session.setAttribute(WebSessionAttributes.SESSION_ID, dbSessionId);
        return session;
    }

    private void stubActiveSession() {
        when(sessionService.validateAndTouch(dbSessionId, userId)).thenReturn(true);
        PlatformUserDetails active = principal(UserStatus.ACTIVE);
        when(userDetailsService.loadPrincipal(EMAIL, dbSessionId)).thenReturn(active);
    }

    private PlatformUserDetails principal(UserStatus status) {
        PlatformUser user = mock(PlatformUser.class);
        when(user.getId()).thenReturn(userId);
        when(user.getEmail()).thenReturn(EMAIL);
        when(user.getPlatformRole()).thenReturn(PlatformRole.PRINCIPAL);
        when(user.getStatus()).thenReturn(status);
        return new PlatformUserDetails(user, "greenvalley", null, dbSessionId);
    }
}
