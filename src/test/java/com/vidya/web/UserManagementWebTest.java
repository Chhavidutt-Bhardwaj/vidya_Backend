package com.vidya.web;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.config.jackson.JacksonConfig;
import com.vidya.master.analytics.service.PlatformDashboardService;
import com.vidya.security.access.AccessScope;
import com.vidya.security.access.dto.PermissionOverrideResponse;
import com.vidya.security.access.dto.UserRoleResponse;
import com.vidya.security.access.entity.UserPermissionOverride;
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
import com.vidya.security.session.entity.LoginEventType;
import com.vidya.security.session.entity.SessionStatus;
import com.vidya.security.session.entity.UserSession;
import com.vidya.security.session.service.SessionService;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.security.usermanagement.AccountAction;
import com.vidya.security.usermanagement.PlatformUserManagementService;
import com.vidya.security.usermanagement.UserManagementViews;
import com.vidya.tenant.registry.TenantRegistryService;
import com.vidya.web.app.school.SchoolViewHelper;
import com.vidya.web.app.users.UserViewHelper;
import com.vidya.web.app.users.UserWebController;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.RequestBuilder;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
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
 * Step 3.5: Platform User Management pages through the real web security chain (session + CSRF), method
 * security, the real controller and Thymeleaf templates. The service is mocked; its database behaviour and
 * the account rules are covered by {@code UserManagementPostgresIntegrationTest}.
 */
@WebMvcTest(controllers = {UserWebController.class, WebNotFoundController.class})
@Import({WebSecurityConfig.class, WebSessionManager.class, WebNavigation.class, SecurityConfig.class,
        CustomAuthenticationEntryPoint.class, CustomAccessDeniedHandler.class, JacksonConfig.class,
        SchoolViewHelper.class, UserViewHelper.class})
class UserManagementWebTest {

    private static final String EMAIL = "ops@vidya.test";
    private static final String CODE = "USR-TARGET01";
    private static final String DETAIL = "/app/users/" + CODE;
    private static final Set<String> ALL = Set.of("USER_READ", "USER_CREATE", "USER_UPDATE", "ACCESS_CONTROL_READ",
            "ACCESS_CONTROL_MANAGE", "SESSION_READ", "SESSION_MANAGE", "AUDIT_READ");

    @Autowired private MockMvc mvc;

    @MockitoBean private PlatformUserManagementService userService;
    @MockitoBean private AuthService authService;
    @MockitoBean private SessionService sessionService;
    @MockitoBean private PlatformUserDetailsService userDetailsService;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private TenantRegistryService tenantRegistryService;
    @MockitoBean private TenantAuthorizationService tenantAuthorizationService;
    @MockitoBean private PlatformDashboardService platformDashboardService;

    private UUID userId;
    private UUID dbSessionId;
    private UUID targetId;
    private UUID assignmentId;
    private UUID targetSessionId;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        dbSessionId = UUID.randomUUID();
        targetId = UUID.randomUUID();
        assignmentId = UUID.randomUUID();
        targetSessionId = UUID.randomUUID();
        when(sessionService.find(dbSessionId)).thenReturn(Optional.of(mock(UserSession.class)));
        when(sessionService.validateAndTouch(dbSessionId, userId)).thenReturn(true);
        Map<UserStatus, Long> byStatus = new EnumMap<>(UserStatus.class);
        byStatus.put(UserStatus.ACTIVE, 7L);
        byStatus.put(UserStatus.INACTIVE, 2L);
        byStatus.put(UserStatus.SUSPENDED, 1L);
        byStatus.put(UserStatus.DELETED, 0L);
        when(userService.overview()).thenReturn(new UserManagementViews.Overview(10, byStatus, 1));
        when(userService.filterRoles()).thenReturn(List.of(new UserManagementViews.RoleOption(UUID.randomUUID(),
                "PLATFORM_STAFF", "Platform Staff", AccessScope.PLATFORM, false)));
        when(userService.search(any(), any(Pageable.class)))
                .thenAnswer(i -> new PageImpl<>(List.of(row()), i.getArgument(1), 1));
        when(userService.creatableTypes()).thenReturn(List.of(PlatformRole.PLATFORM_STAFF, PlatformRole.PLATFORM_ADMIN));
        detail(UserStatus.ACTIVE, false, null);
    }

    // ================================================================== access

    @Test
    @DisplayName("Anonymous visitors are sent to sign-in; nothing is loaded")
    void anonymous() throws Exception {
        mvc.perform(get("/app/users")).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login"));
        mvc.perform(get(DETAIL)).andExpect(status().is3xxRedirection());
        mvc.perform(post(DETAIL + "/account").with(csrf()).param("action", "SUSPEND")).andExpect(status().is3xxRedirection());
        verifyNoInteractions(userService);
    }

    @Test
    @DisplayName("School owners, principals, teachers, parents and students are refused (USER_READ alone is not enough)")
    void schoolAccountsRefused() throws Exception {
        for (PlatformRole role : List.of(PlatformRole.SCHOOL_OWNER, PlatformRole.PRINCIPAL, PlatformRole.TEACHER,
                PlatformRole.PARENT, PlatformRole.STUDENT)) {
            MockHttpSession session = signIn(role, ALL);
            assertThat(mvc.perform(get("/app/users").session(session)).andReturn().getResponse().getStatus())
                    .as(role.name()).isEqualTo(403);
            assertThat(mvc.perform(get(DETAIL).session(session)).andReturn().getResponse().getStatus()).isEqualTo(403);
            assertThat(mvc.perform(post("/app/users").with(csrf()).session(session).param("email", "x@y.test"))
                    .andReturn().getResponse().getStatus()).isEqualTo(403);
        }
        verifyNoInteractions(userService);
    }

    @Test
    @DisplayName("Platform staff: no USER_READ → 403; read only → no buttons and every change 403")
    void readOnlyStaff() throws Exception {
        mvc.perform(get("/app/users").session(signIn(PlatformRole.PLATFORM_STAFF, Set.of("DASHBOARD_READ"))))
                .andExpect(status().isForbidden());
        MockHttpSession readOnly = signIn(PlatformRole.PLATFORM_STAFF, Set.of("USER_READ"));
        String list = body(get("/app/users").session(readOnly));
        assertThat(list).doesNotContain("data-action=\"create\"");
        String html = body(get(DETAIL).session(readOnly));
        assertThat(html).doesNotContain("data-action=\"SUSPEND\"", "data-action=\"EDIT\"", "data-tab=\"access\"",
                "data-tab=\"sessions\"", "data-tab=\"activity\"");
        mvc.perform(get("/app/users/new").session(readOnly)).andExpect(status().isForbidden());
        mvc.perform(post(DETAIL + "/account").with(csrf()).session(readOnly).param("action", "SUSPEND").param("reason", "x"))
                .andExpect(status().isForbidden());
        mvc.perform(post(DETAIL + "/roles").with(csrf()).session(readOnly).param("roleId", UUID.randomUUID().toString()))
                .andExpect(status().isForbidden());
        mvc.perform(post(DETAIL + "/sessions/revoke-all").with(csrf()).session(readOnly)).andExpect(status().isForbidden());
        verify(userService, never()).changeAccount(any(), any(), any(), any());
        verify(userService, never()).assignRole(any(), any(), any());
        verify(userService, never()).revokeAllSessions(any());
    }

    @Test
    @DisplayName("Every state-changing form requires a CSRF token")
    void csrfRequired() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        for (String path : List.of("", "/USR-TARGET01/edit", "/USR-TARGET01/account", "/USR-TARGET01/roles",
                "/USR-TARGET01/roles/" + assignmentId + "/revoke", "/USR-TARGET01/sessions/" + targetSessionId + "/revoke",
                "/USR-TARGET01/sessions/revoke-all")) {
            mvc.perform(post("/app/users" + path).session(session).param("action", "SUSPEND").param("reason", "r"))
                    .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login?expired"));
        }
        verify(userService, never()).create(any());
        verify(userService, never()).changeAccount(any(), any(), any(), any());
    }

    @Test
    @DisplayName("Sidebar: Platform users links to the module")
    void navigation() throws Exception {
        assertThat(body(get("/app/users").session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL)))).contains("href=\"/app/users\"");
    }

    // ================================================================== directory

    @Test
    @DisplayName("Directory: counts, rows with type, roles, status, lock and last sign-in; no database ids")
    void listRenders() throws Exception {
        String html = body(get("/app/users").session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL)));
        assertThat(html).contains("data-kpi=\"total\"", "data-kpi=\"locked\"", "Asha Rao", CODE, "asha@vidya.test",
                "Platform Staff", "data-field=\"locked\"", "data-action=\"create\"");
        assertThat(html).doesNotContain(targetId.toString()).doesNotContain("password");
    }

    @Test
    @DisplayName("Directory: search, type, status, role, lock, sort and paging reach the query")
    void filtersParsed() throws Exception {
        mvc.perform(get("/app/users").session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL))
                .param("q", "  asha ").param("type", "platform_staff").param("status", "SUSPENDED")
                .param("role", "PLATFORM_STAFF").param("lock", "LOCKED").param("sort", "email").param("dir", "asc")
                .param("page", "3").param("size", "50")).andExpect(status().isOk());
        ArgumentCaptor<UserManagementViews.SearchCriteria> c = ArgumentCaptor.forClass(UserManagementViews.SearchCriteria.class);
        ArgumentCaptor<Pageable> p = ArgumentCaptor.forClass(Pageable.class);
        verify(userService).search(c.capture(), p.capture());
        assertThat(c.getValue().search()).isEqualTo("asha");
        assertThat(c.getValue().accountTypes()).containsExactly(PlatformRole.PLATFORM_STAFF);
        assertThat(c.getValue().statuses()).containsExactly(UserStatus.SUSPENDED);
        assertThat(c.getValue().roleCode()).isEqualTo("PLATFORM_STAFF");
        assertThat(c.getValue().lock()).isEqualTo(UserManagementViews.LockFilter.LOCKED);
        assertThat(p.getValue().getPageNumber()).isEqualTo(3);
        assertThat(p.getValue().getPageSize()).isEqualTo(50);
        assertThat(p.getValue().getSort().getOrderFor("email").isAscending()).isTrue();
    }

    @Test
    @DisplayName("Directory: school account types, injected sort keys and bad values fall back to safe defaults")
    void badFilters() throws Exception {
        String html = body(get("/app/users").session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL))
                .param("type", "SCHOOL_OWNER").param("status", "DROP").param("role", "x' or 1=1").param("lock", "nope")
                .param("sort", "passwordHash").param("size", "9999").param("q", "<script>alert(1)</script>"));
        ArgumentCaptor<UserManagementViews.SearchCriteria> c = ArgumentCaptor.forClass(UserManagementViews.SearchCriteria.class);
        ArgumentCaptor<Pageable> p = ArgumentCaptor.forClass(Pageable.class);
        verify(userService).search(c.capture(), p.capture());
        assertThat(c.getValue().accountTypes()).isEmpty();
        assertThat(c.getValue().statuses()).isEmpty();
        assertThat(c.getValue().roleCode()).isNull();
        assertThat(c.getValue().lock()).isEqualTo(UserManagementViews.LockFilter.ANY);
        assertThat(p.getValue().getPageSize()).isEqualTo(20);
        assertThat(p.getValue().getSort().getOrderFor("createdAt")).isNotNull();
        assertThat(p.getValue().getSort().getOrderFor("passwordHash")).isNull();
        assertThat(html).doesNotContain("<script>alert(1)</script>");
    }

    @Test
    @DisplayName("Directory: empty, filtered-empty and error states")
    void listStates() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        when(userService.search(any(), any(Pageable.class))).thenAnswer(i -> new PageImpl<>(List.of(), i.getArgument(1), 0));
        assertThat(body(get("/app/users").session(session))).contains("data-state=\"empty\"", "No platform or community accounts");
        assertThat(body(get("/app/users").session(session).param("q", "zzz"))).contains("No accounts match");
        when(userService.search(any(), any(Pageable.class))).thenThrow(new DataAccessResourceFailureException("db down"));
        assertThat(body(get("/app/users").session(session))).contains("data-state=\"error\"").doesNotContain("db down");
    }

    // ================================================================== profile

    @Test
    @DisplayName("Profile: every tab renders; unknown and malformed codes are 404")
    void profileTabs() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        assertThat(body(get(DETAIL).session(session))).contains("data-panel=\"overview\"", "Asha Rao", "data-action=\"SUSPEND\"",
                "data-action=\"LOCK\"", "data-action=\"EDIT\"").doesNotContain(targetId.toString());
        assertThat(body(get(DETAIL).session(session).param("tab", "access"))).contains("data-panel=\"access\"",
                "PLATFORM_STAFF", "SCHOOL_READ", "data-section=\"overrides\"", "DENY", "data-action=\"REVOKE_ROLE\"");
        assertThat(body(get(DETAIL).session(session).param("tab", "sessions"))).contains("data-panel=\"sessions\"",
                "203.0.113.9", "data-action=\"REVOKE_SESSION\"", "data-action=\"REVOKE_ALL_SESSIONS\"", "Sign-in failed");
        assertThat(body(get(DETAIL).session(session).param("tab", "activity"))).contains("data-panel=\"activity\"",
                "Status or lock changed", "Ops Admin", "Suspended for review");
        when(userService.findByCode("USR-MISSING1")).thenReturn(Optional.empty());
        mvc.perform(get("/app/users/USR-MISSING1").session(session)).andExpect(status().isNotFound());
        mvc.perform(get("/app/users/bad code!").session(session)).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Own account and accounts with more authority show why they cannot be changed, with no buttons")
    void restrictedAccount() throws Exception {
        detail(UserStatus.ACTIVE, false, "You cannot change your own account from User Management.");
        String html = body(get(DETAIL).session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL)));
        assertThat(html).contains("data-field=\"restriction\"").doesNotContain("data-action=\"SUSPEND\"")
                .doesNotContain("data-action=\"EDIT\"");
        mvc.perform(post(DETAIL + "/account").with(csrf()).session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL))
                        .param("action", "SUSPEND").param("reason", "x"))
                .andExpect(redirectedUrl(DETAIL)).andExpect(flash().attributeExists("flashError"));
        verify(userService, never()).changeAccount(any(), any(), any(), any());
    }

    // ================================================================== create

    @Test
    @DisplayName("Create: valid → redirect to the profile with the temporary password once; never in the URL")
    void create() throws Exception {
        when(userService.create(any())).thenReturn(new UserManagementViews.Created("USR-NEW00001", "new@vidya.test", "Vtemp#123456@"));
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        MvcResult r = mvc.perform(post("/app/users").with(csrf()).session(session).param("firstName", "New")
                        .param("lastName", "User").param("email", "new@vidya.test").param("accountType", "PLATFORM_STAFF")
                        .param("password", "chosen").param("createdBy", UUID.randomUUID().toString()))
                .andExpect(redirectedUrl("/app/users/USR-NEW00001")).andReturn();
        assertThat(r.getFlashMap().get("newCredentials"))
                .isEqualTo(new UserWebController.NewCredentials("new@vidya.test", "Vtemp#123456@"));
        ArgumentCaptor<UserManagementViews.CreateCommand> cmd = ArgumentCaptor.forClass(UserManagementViews.CreateCommand.class);
        verify(userService).create(cmd.capture());
        assertThat(cmd.getValue().accountType()).isEqualTo(PlatformRole.PLATFORM_STAFF);

        Optional<UserManagementViews.Detail> existing = userService.findByCode(CODE);
        when(userService.findByCode("USR-NEW00001")).thenReturn(existing);
        // Real flow: the flash is kept in the session and consumed by the first page view only.
        assertThat(body(get("/app/users/USR-NEW00001").session(session))).contains("Vtemp#123456@", "data-flash-credentials");
        assertThat(body(get("/app/users/USR-NEW00001").session(session))).doesNotContain("Vtemp#123456@");
    }

    @Test
    @DisplayName("Create: a type the actor cannot grant (Super Admin), duplicates and invalid input re-show the form")
    void createRefusals() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, ALL);
        String forged = mvc.perform(post("/app/users").with(csrf()).session(session).param("firstName", "Eve")
                        .param("lastName", "X").param("email", "eve@vidya.test").param("accountType", "PLATFORM_SUPER_ADMIN"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(forged).contains("data-field=\"form-error\"", "eve@vidya.test");
        verify(userService, never()).create(any());

        org.mockito.Mockito.doThrow(new DuplicateResourceException("An account with this e-mail address already exists.")).when(userService).create(any());
        assertThat(mvc.perform(post("/app/users").with(csrf()).session(session).param("firstName", "A").param("lastName", "B")
                .param("email", "dup@vidya.test").param("accountType", "PLATFORM_STAFF")).andReturn().getResponse()
                .getContentAsString()).contains("already exists");

        org.mockito.Mockito.doThrow(new BusinessException("VALIDATION_ERROR", "Enter a valid e-mail address.")).when(userService).create(any());
        assertThat(mvc.perform(post("/app/users").with(csrf()).session(session).param("firstName", "A").param("lastName", "B")
                .param("email", "nope").param("accountType", "PLATFORM_STAFF")).andReturn().getResponse()
                .getContentAsString()).contains("Enter a valid e-mail address.");

        org.mockito.Mockito.doThrow(new AccessDeniedException("You cannot grant permissions you do not hold: [X]")).when(userService).create(any());
        assertThat(mvc.perform(post("/app/users").with(csrf()).session(session).param("firstName", "A").param("lastName", "B")
                .param("email", "a@vidya.test").param("accountType", "PLATFORM_ADMIN")).andReturn().getResponse()
                .getContentAsString()).contains("more authority");
    }

    // ================================================================== edit

    @Test
    @DisplayName("Edit: saves name, e-mail, phone with the version; account type or status in the request are ignored")
    void edit() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        assertThat(body(get(DETAIL + "/edit").session(session))).contains("name=\"version\"", "asha@vidya.test");
        mvc.perform(post(DETAIL + "/edit").with(csrf()).session(session).param("firstName", "Asha").param("lastName", "Rao")
                        .param("email", "asha.rao@vidya.test").param("phone", "").param("version", "4")
                        .param("platformRole", "PLATFORM_SUPER_ADMIN").param("status", "ACTIVE"))
                .andExpect(redirectedUrl(DETAIL)).andExpect(flash().attributeExists("flashSuccess"));
        verify(userService).updateProfile(targetId, new UserManagementViews.ProfileCommand("Asha", "Rao",
                "asha.rao@vidya.test", "", 4));
    }

    @Test
    @DisplayName("Edit: invalid values re-show the form; a concurrent change is reported, nothing saved")
    void editRefusals() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        org.mockito.Mockito.doThrow(new BusinessException("VALIDATION_ERROR", "First name is required.")).when(userService).updateProfile(any(), any());
        assertThat(mvc.perform(post(DETAIL + "/edit").with(csrf()).session(session).param("firstName", "")
                .param("lastName", "Rao").param("email", "a@vidya.test").param("version", "4")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).contains("First name is required.");
        org.mockito.Mockito.doThrow(new OptimisticLockingFailureException("v")).when(userService).updateProfile(any(), any());
        mvc.perform(post(DETAIL + "/edit").with(csrf()).session(session).param("firstName", "A").param("lastName", "B")
                        .param("email", "a@vidya.test").param("version", "3"))
                .andExpect(redirectedUrl(DETAIL))
                .andExpect(flash().attribute("flashError", org.hamcrest.Matchers.containsString("changed this account")));
    }

    // ================================================================== account actions

    @Test
    @DisplayName("Account: suspend needs a reason; lock needs a known duration; actions are passed with the target from the server")
    void accountActions() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        mvc.perform(post(DETAIL + "/account").with(csrf()).session(session).param("action", "SUSPEND"))
                .andExpect(flash().attribute("flashError", "Give a reason."));
        mvc.perform(post(DETAIL + "/account").with(csrf()).session(session).param("action", "LOCK").param("reason", "x")
                .param("lockFor", "P9999D")).andExpect(flash().attributeExists("flashError"));
        mvc.perform(post(DETAIL + "/account").with(csrf()).session(session).param("action", "ACTIVATE"))
                .andExpect(flash().attributeExists("flashError")); // not applicable to ACTIVE
        mvc.perform(post(DETAIL + "/account").with(csrf()).session(session).param("action", "DELETE"))
                .andExpect(flash().attributeExists("flashError"));
        verify(userService, never()).changeAccount(any(), any(), any(), any());

        when(userService.changeAccount(eq(targetId), eq(AccountAction.SUSPEND), any(), any())).thenReturn(2);
        mvc.perform(post(DETAIL + "/account").with(csrf()).session(session).param("action", "SUSPEND")
                        .param("reason", "Review").param("userId", UUID.randomUUID().toString()))
                .andExpect(redirectedUrl(DETAIL)).andExpect(flash().attribute("flashSuccess", "Account suspended. 2 active session(s) ended."));
        mvc.perform(post(DETAIL + "/account").with(csrf()).session(session).param("action", "LOCK")
                .param("reason", "Too many attempts").param("lockFor", "PT24H")).andExpect(flash().attributeExists("flashSuccess"));
        verify(userService).changeAccount(targetId, AccountAction.LOCK, "Too many attempts", Duration.ofHours(24));
    }

    @Test
    @DisplayName("Account: the service's refusals (last Super Admin, more authority) become messages, not error pages")
    void accountRefusals() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        org.mockito.Mockito.doThrow(new BusinessException("BUSINESS_ERROR",
                "This is the last usable Super Admin account. Make another account a usable Super Admin first.")).when(userService).changeAccount(any(), any(), any(), any());
        mvc.perform(post(DETAIL + "/account").with(csrf()).session(session).param("action", "DEACTIVATE").param("reason", "x"))
                .andExpect(flash().attribute("flashError", org.hamcrest.Matchers.containsString("last usable Super Admin")));
        org.mockito.Mockito.doThrow(new AccessDeniedException("This account has more authority than you can grant, so you cannot change it.")).when(userService).changeAccount(any(), any(), any(), any());
        mvc.perform(post(DETAIL + "/account").with(csrf()).session(session).param("action", "DEACTIVATE").param("reason", "x"))
                .andExpect(flash().attribute("flashError", org.hamcrest.Matchers.containsString("more authority")));
    }

    // ================================================================== roles and sessions

    @Test
    @DisplayName("Roles: assign / revoke call the service with the server-loaded account; malformed ids are refused")
    void roles() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        UUID roleId = UUID.randomUUID();
        when(userService.assignRole(targetId, roleId, "Covering support")).thenReturn("Platform Staff");
        mvc.perform(post(DETAIL + "/roles").with(csrf()).session(session).param("roleId", roleId.toString())
                        .param("notes", "Covering support").param("permissionCode", "ACCESS_CONTROL_MANAGE"))
                .andExpect(redirectedUrl(DETAIL + "?tab=access")).andExpect(flash().attribute("flashSuccess", "Role Platform Staff assigned."));
        mvc.perform(post(DETAIL + "/roles").with(csrf()).session(session).param("roleId", "PLATFORM_SUPER_ADMIN"))
                .andExpect(flash().attribute("flashError", "Choose a role."));
        when(userService.revokeRole(targetId, assignmentId)).thenReturn("Platform Staff");
        mvc.perform(post(DETAIL + "/roles/" + assignmentId + "/revoke").with(csrf()).session(session))
                .andExpect(flash().attribute("flashSuccess", "Role Platform Staff revoked."));
        org.mockito.Mockito.doThrow(new AccessDeniedException("You cannot grant permissions you do not hold: [X]")).when(userService).assignRole(any(), any(), any());
        mvc.perform(post(DETAIL + "/roles").with(csrf()).session(session).param("roleId", roleId.toString()))
                .andExpect(flash().attribute("flashError", org.hamcrest.Matchers.containsString("do not hold")));
    }

    @Test
    @DisplayName("Sessions: revoke one / all for the server-loaded account")
    void sessions() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL);
        mvc.perform(post(DETAIL + "/sessions/" + targetSessionId + "/revoke").with(csrf()).session(session))
                .andExpect(redirectedUrl(DETAIL + "?tab=sessions")).andExpect(flash().attributeExists("flashSuccess"));
        verify(userService).revokeSession(targetId, targetSessionId);
        when(userService.revokeAllSessions(targetId)).thenReturn(3);
        mvc.perform(post(DETAIL + "/sessions/revoke-all").with(csrf()).session(session))
                .andExpect(flash().attribute("flashSuccess", "3 session(s) revoked."));
    }

    // ================================================================== fixtures

    private String body(RequestBuilder request) throws Exception {
        return mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private UserManagementViews.UserRow row() {
        return new UserManagementViews.UserRow(CODE, "Asha Rao", "asha@vidya.test", PlatformRole.PLATFORM_STAFF,
                AccessScope.PLATFORM, UserStatus.ACTIVE, true, Instant.now().plusSeconds(600), Instant.now(), Instant.now(),
                List.of("PLATFORM_STAFF"));
    }

    private void detail(UserStatus status, boolean locked, String restriction) {
        UUID actor = UUID.randomUUID();
        UserManagementViews.Profile profile = new UserManagementViews.Profile(CODE, "Asha", "Rao", "Asha Rao",
                "asha@vidya.test", "+919800000000", PlatformRole.PLATFORM_STAFF, AccessScope.PLATFORM, status, locked,
                null, 0, Instant.now(), Instant.now(), "Ops Admin", Instant.now(), null, 4);
        AccountAction.Facts facts = new AccountAction.Facts(status, locked);
        UserManagementViews.AccessView access = new UserManagementViews.AccessView(false, List.of(
                new UserRoleResponse(null, UUID.randomUUID(), "PLATFORM_STAFF", "Platform Staff", AccessScope.PLATFORM, null,
                        true, true, true, null, null, null, null, null),
                new UserRoleResponse(assignmentId, UUID.randomUUID(), "SUPPORT_DESK", "Support desk", AccessScope.PLATFORM, null,
                        false, true, true, null, null, null, actor, Instant.now())),
                List.of("SCHOOL_READ", "USER_READ"),
                List.of(new PermissionOverrideResponse(UUID.randomUUID(), targetId, "PAYMENT_READ",
                        UserPermissionOverride.Effect.DENY, "Not needed", null, actor, Instant.now())),
                Map.of(actor, "Ops Admin"));
        List<UserManagementViews.SessionView> sessions = List.of(new UserManagementViews.SessionView(targetSessionId,
                SessionStatus.ACTIVE, true, "203.0.113.9", "DESKTOP", "Firefox", "Linux", Instant.now(), Instant.now(),
                Instant.now().plusSeconds(3600), null, null));
        List<UserManagementViews.LoginEvent> logins = List.of(new UserManagementViews.LoginEvent(LoginEventType.LOGIN_FAILED,
                "BAD_CREDENTIALS", "203.0.113.9", "DESKTOP", "Firefox", "Linux", Instant.now()));
        List<UserManagementViews.AuditEntry> audit = List.of(new UserManagementViews.AuditEntry("STATUS_CHANGE", "Ops Admin",
                Instant.now(), Map.of("status", "SUSPENDED", "reason", "Suspended for review")));
        when(userService.findByCode(CODE)).thenReturn(Optional.of(new UserManagementViews.Detail(targetId, profile, false,
                restriction, facts, restriction == null ? AccountAction.applicable(facts) : List.of(), access, sessions,
                logins, audit)));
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
        EffectiveAccess access = new EffectiveAccess(userId, role, role.getScope(), ownSchool, Set.of(role.name()),
                Set.of(role.name()), new HashSet<>(permissions), Set.of(), role == PlatformRole.PLATFORM_SUPER_ADMIN, Instant.now());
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
