package com.vidya.web;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.api.ApiResponseCode;
import com.vidya.config.jackson.JacksonConfig;
import com.vidya.master.analytics.service.PlatformDashboardService;
import com.vidya.security.access.AccessScope;
import com.vidya.security.access.dto.UserRoleResponse;
import com.vidya.security.access.entity.AccessPermission;
import com.vidya.security.access.entity.UserPermissionOverride;
import com.vidya.security.access.service.AccessExplanation;
import com.vidya.security.access.service.EffectiveAccess;
import com.vidya.security.accessmanagement.AccessManagementViews;
import com.vidya.security.accessmanagement.PlatformAccessManagementService;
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
import com.vidya.security.usermanagement.UserManagementViews;
import com.vidya.tenant.registry.TenantRegistryService;
import com.vidya.web.app.access.AccessViewHelper;
import com.vidya.web.app.access.AccessWebController;
import com.vidya.web.app.school.SchoolViewHelper;
import com.vidya.web.app.users.UserViewHelper;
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
import org.springframework.test.web.servlet.RequestBuilder;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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
import static org.mockito.Mockito.doThrow;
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
 * Step 3.6: Roles &amp; access pages through the real web security chain (session + CSRF), method security,
 * the real controller and Thymeleaf templates. The service is mocked; its rules and database behaviour are
 * covered by {@code AccessManagementPostgresIntegrationTest}.
 */
@WebMvcTest(controllers = {AccessWebController.class, WebNotFoundController.class})
@Import({WebSecurityConfig.class, WebSessionManager.class, WebNavigation.class, SecurityConfig.class,
        CustomAuthenticationEntryPoint.class, CustomAccessDeniedHandler.class, JacksonConfig.class,
        SchoolViewHelper.class, UserViewHelper.class, AccessViewHelper.class})
class AccessManagementWebTest {

    private static final String EMAIL = "ops@vidya.test";
    private static final String ROLE = "SUPPORT_DESK";
    private static final String USER = "USR-TARGET01";
    private static final String ROLE_PAGE = "/app/access/roles/" + ROLE;
    private static final String USER_PAGE = "/app/access/users/" + USER;
    private static final Set<String> READ = Set.of("ACCESS_CONTROL_READ");
    private static final Set<String> MANAGE = Set.of("ACCESS_CONTROL_READ", "ACCESS_CONTROL_MANAGE");

    @Autowired private MockMvc mvc;

    @MockitoBean private PlatformAccessManagementService access;
    @MockitoBean private AuthService authService;
    @MockitoBean private SessionService sessionService;
    @MockitoBean private PlatformUserDetailsService userDetailsService;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private TenantRegistryService tenantRegistryService;
    @MockitoBean private TenantAuthorizationService tenantAuthorizationService;
    @MockitoBean private PlatformDashboardService platformDashboardService;

    private UUID userId;
    private UUID dbSessionId;
    private UUID roleId;
    private UUID permissionId;
    private UUID targetId;
    private UUID assignmentId;
    private UUID overrideId;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        dbSessionId = UUID.randomUUID();
        roleId = UUID.randomUUID();
        permissionId = UUID.randomUUID();
        targetId = UUID.randomUUID();
        assignmentId = UUID.randomUUID();
        overrideId = UUID.randomUUID();
        when(sessionService.find(dbSessionId)).thenReturn(Optional.of(mock(UserSession.class)));
        when(sessionService.validateAndTouch(dbSessionId, userId)).thenReturn(true);
        when(access.overview()).thenReturn(new AccessManagementViews.Overview(12, 11, 64, 63, 5, 3, 2, 1, List.of(
                new AccessManagementViews.Activity("ROLE", "Support desk", ROLE, null, "UPDATE", "Ops Admin", Instant.now(),
                        Map.of("permissionsAdded", "SCHOOL_READ")),
                new AccessManagementViews.Activity("USER", "Asha Rao", null, USER, "UPDATE", "Ops Admin", Instant.now(),
                        Map.of("overrideSet", "PAYMENT_READ", "effect", "DENY")))));
        when(access.roles(any(), any(Pageable.class))).thenAnswer(i -> new PageImpl<>(List.of(new AccessManagementViews.RoleRow(
                roleId, ROLE, "Support desk", "Answers schools", AccessScope.PLATFORM, true, false, false, 4, 2)), i.getArgument(1), 1));
        when(access.permissionModules()).thenReturn(List.of("ACCESS_CONTROL", "SCHOOL"));
        when(access.permissions(any(), any(Pageable.class))).thenAnswer(i -> new PageImpl<>(List.of(
                permission("ACCESS_CONTROL_MANAGE", "ACCESS_CONTROL", true),
                permission("SCHOOL_READ", "SCHOOL", false)), i.getArgument(1), 2));
        when(access.users(any(), any(Pageable.class))).thenAnswer(i -> new PageImpl<>(List.of(new UserManagementViews.UserRow(USER,
                "Asha Rao", "asha@vidya.test", PlatformRole.PLATFORM_STAFF, AccessScope.PLATFORM, UserStatus.ACTIVE, false,
                null, null, Instant.now(), List.of(ROLE))), i.getArgument(1), 1));
        when(access.overrides(any(), any(Pageable.class))).thenAnswer(i -> new PageImpl<>(List.of(overrideView()), i.getArgument(1), 1));
        when(access.roleHolders(eq(roleId), any(Pageable.class))).thenAnswer(i -> new PageImpl<>(List.of(new AccessManagementViews.Holder(
                USER, "Asha Rao", "asha@vidya.test", PlatformRole.PLATFORM_STAFF, UserStatus.ACTIVE, false)), i.getArgument(1), 1));
        role(null, false, Set.of());
        user(null);
        when(access.explain(USER)).thenReturn(Optional.of(new AccessManagementViews.UserExplanation(summary(),
                new AccessExplanation(new EffectiveAccess(targetId, PlatformRole.PLATFORM_STAFF, AccessScope.PLATFORM, null,
                        Set.of("PLATFORM_STAFF", ROLE), Set.of("PLATFORM_STAFF", ROLE), Set.of("SCHOOL_READ"), Set.of(), false, Instant.now()),
                        List.of(new AccessExplanation.RoleSource("PLATFORM_STAFF", "Platform Staff", AccessScope.PLATFORM,
                                        AccessExplanation.RoleVia.ACCOUNT_TYPE, false, true, null, null),
                                new AccessExplanation.RoleSource(ROLE, "Support desk", AccessScope.PLATFORM,
                                        AccessExplanation.RoleVia.ASSIGNMENT, false, true, null, null)),
                        List.of(new AccessExplanation.Line("SCHOOL_READ", "Read schools", "SCHOOL", List.of("Support desk"), false,
                                        false, false, AccessExplanation.Outcome.ALLOWED),
                                new AccessExplanation.Line("PAYMENT_READ", "Read payments", "PAYMENT", List.of("Support desk"), false,
                                        false, true, AccessExplanation.Outcome.DENIED))))));
    }

    // ================================================================== access

    @Test
    @DisplayName("Anonymous visitors are sent to sign-in; nothing is loaded or changed")
    void anonymous() throws Exception {
        for (String path : List.of("/app/access", "/app/access/roles", ROLE_PAGE, "/app/access/permissions",
                "/app/access/users", USER_PAGE, USER_PAGE + "/effective", "/app/access/overrides")) {
            mvc.perform(get(path)).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login"));
        }
        mvc.perform(post(USER_PAGE + "/overrides").with(csrf()).param("effect", "GRANT")).andExpect(status().is3xxRedirection());
        verifyNoInteractions(access);
    }

    @Test
    @DisplayName("School and community accounts are refused even with ACCESS_CONTROL_READ/MANAGE")
    void nonPlatformAccountsRefused() throws Exception {
        for (PlatformRole role : List.of(PlatformRole.SCHOOL_OWNER, PlatformRole.PRINCIPAL, PlatformRole.TEACHER,
                PlatformRole.COMMUNITY_ADMIN, PlatformRole.FIELD_AGENT)) {
            MockHttpSession session = signIn(role, MANAGE);
            for (String path : List.of("/app/access", "/app/access/roles", ROLE_PAGE, "/app/access/permissions",
                    "/app/access/users", USER_PAGE, USER_PAGE + "/effective", "/app/access/overrides", "/app/access/roles/new")) {
                assertThat(mvc.perform(get(path).session(session)).andReturn().getResponse().getStatus())
                        .as(role + " " + path).isEqualTo(403);
            }
            assertThat(mvc.perform(post(USER_PAGE + "/overrides").with(csrf()).session(session)
                    .param("permissionId", permissionId.toString()).param("effect", "GRANT").param("reason", "r"))
                    .andReturn().getResponse().getStatus()).isEqualTo(403);
            assertThat(mvc.perform(post("/app/access/roles").with(csrf()).session(session).param("code", "X_ROLE"))
                    .andReturn().getResponse().getStatus()).isEqualTo(403);
        }
        verifyNoInteractions(access);
    }

    @Test
    @DisplayName("Platform staff without ACCESS_CONTROL_READ → 403; read only → no controls and every change 403")
    void readOnly() throws Exception {
        mvc.perform(get("/app/access").session(signIn(PlatformRole.PLATFORM_STAFF, Set.of("USER_READ"))))
                .andExpect(status().isForbidden());
        MockHttpSession session = signIn(PlatformRole.PLATFORM_STAFF, READ);
        role("You can view roles but not change them.", false, Set.of());
        user("You can view this account's access but not change it.");
        assertThat(body(get("/app/access/roles").session(session))).doesNotContain("data-action=\"create-role\"");
        assertThat(body(get(ROLE_PAGE).session(session))).doesNotContain("data-action=\"EDIT_ROLE\"",
                "data-action=\"ADD_PERMISSIONS\"", "data-action=\"REMOVE_PERMISSION\"", "data-action=\"DELETE_ROLE\"");
        assertThat(body(get(USER_PAGE).session(session))).doesNotContain("data-action=\"ASSIGN_ROLE\"",
                "data-action=\"REVOKE_ROLE\"", "data-action=\"SET_OVERRIDE\"", "data-action=\"REMOVE_OVERRIDE\"");
        mvc.perform(get("/app/access/roles/new").session(session)).andExpect(status().isForbidden());
        for (String path : List.of("/app/access/roles", ROLE_PAGE + "/edit", ROLE_PAGE + "/status", ROLE_PAGE + "/permissions",
                ROLE_PAGE + "/permissions/" + permissionId + "/remove", ROLE_PAGE + "/delete", USER_PAGE + "/roles",
                USER_PAGE + "/roles/" + assignmentId + "/revoke", USER_PAGE + "/overrides",
                USER_PAGE + "/overrides/" + overrideId + "/remove")) {
            assertThat(mvc.perform(post(path).with(csrf()).session(session)).andReturn().getResponse().getStatus())
                    .as(path).isEqualTo(403);
        }
        verify(access, never()).createRole(any());
        verify(access, never()).setOverride(any(), any(), any(), any(), any());
        verify(access, never()).removeOverride(any(), any());
        verify(access, never()).deleteRole(any());
    }

    @Test
    @DisplayName("Every state-changing form requires a CSRF token")
    void csrfRequired() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, MANAGE);
        for (String path : List.of("/app/access/roles", ROLE_PAGE + "/edit", ROLE_PAGE + "/status", ROLE_PAGE + "/permissions",
                ROLE_PAGE + "/permissions/" + permissionId + "/remove", ROLE_PAGE + "/delete", USER_PAGE + "/roles",
                USER_PAGE + "/roles/" + assignmentId + "/revoke", USER_PAGE + "/overrides",
                USER_PAGE + "/overrides/" + overrideId + "/remove")) {
            mvc.perform(post(path).session(session)).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login?expired"));
        }
        verify(access, never()).setOverride(any(), any(), any(), any(), any());
        verify(access, never()).createRole(any());
    }

    @Test
    @DisplayName("Sidebar: Roles & access links to the module")
    void navigation() throws Exception {
        assertThat(body(get("/app/access").session(signIn(PlatformRole.PLATFORM_ADMIN, MANAGE)))).contains("href=\"/app/access\"");
    }

    // ================================================================== reading

    @Test
    @DisplayName("Overview: database counts and recent activity linking to the role and account")
    void overview() throws Exception {
        String html = body(get("/app/access").session(signIn(PlatformRole.PLATFORM_ADMIN, READ)));
        assertThat(html).contains("data-kpi=\"roles\"", "data-kpi=\"denials\"", ">12<", ">64<",
                "href=\"/app/access/roles/SUPPORT_DESK\"", "href=\"/app/access/users/USR-TARGET01\"",
                "Permissions added: SCHOOL_READ", "Effect: DENY");
        when(access.overview()).thenThrow(new DataAccessResourceFailureException("down"));
        assertThat(body(get("/app/access").session(signIn(PlatformRole.PLATFORM_ADMIN, READ)))).contains("data-state=\"error\"");
    }

    @Test
    @DisplayName("Role directory: filters parsed and validated, unknown values ignored, sort whitelisted")
    void roleDirectory() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        String html = body(get("/app/access/roles").session(session).param("q", " desk ").param("scope", "community")
                .param("status", "INACTIVE").param("sort", "code").param("dir", "desc").param("size", "50"));
        assertThat(html).contains("Support desk", "data-action=\"create-role\"", "href=\"/app/access/roles/SUPPORT_DESK\"");
        ArgumentCaptor<AccessManagementViews.RoleCriteria> criteria = ArgumentCaptor.forClass(AccessManagementViews.RoleCriteria.class);
        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(access).roles(criteria.capture(), page.capture());
        assertThat(criteria.getValue()).isEqualTo(new AccessManagementViews.RoleCriteria("desk", AccessScope.COMMUNITY, false));
        assertThat(page.getValue().getPageSize()).isEqualTo(50);
        assertThat(page.getValue().getSort().getOrderFor("code").isDescending()).isTrue();

        body(get("/app/access/roles").session(session).param("scope", "ROOT").param("status", "x")
                .param("sort", "password;drop").param("size", "100000").param("page", "-4"));
        verify(access, org.mockito.Mockito.times(2)).roles(criteria.capture(), page.capture());
        assertThat(criteria.getValue()).isEqualTo(new AccessManagementViews.RoleCriteria(null, null, null));
        assertThat(page.getValue().getPageSize()).isEqualTo(20);
        assertThat(page.getValue().getPageNumber()).isZero();
        assertThat(page.getValue().getSort().getOrderFor("name")).isNotNull();
    }

    @Test
    @DisplayName("Role page: grouped permissions, critical permissions protected, holders, history, confirmation dialogs")
    void rolePage() throws Exception {
        role(null, true, Set.of("ACCESS_CONTROL_MANAGE"));
        String html = body(get(ROLE_PAGE).session(signIn(PlatformRole.PLATFORM_ADMIN, MANAGE)));
        assertThat(html).contains("Access management", "ACCESS_CONTROL_MANAGE", "Critical", "Protected", "data-holder=\"USR-TARGET01\"",
                "data-action=\"EDIT_ROLE\"", "data-action=\"ADD_PERMISSIONS\"", "data-section=\"role-history\"",
                "name=\"_csrf\"", "System role");
        assertThat(html).doesNotContain("data-action=\"DELETE_ROLE\"", "data-action=\"REMOVE_PERMISSION\"");
        role(null, false, Set.of());
        assertThat(body(get(ROLE_PAGE).session(signIn(PlatformRole.PLATFORM_SUPER_ADMIN, MANAGE))))
                .contains("data-action=\"REMOVE_PERMISSION\"", "Remove permission?", "data-action=\"DELETE_ROLE\"");
        mvc.perform(get("/app/access/roles/NOPE_ROLE").session(signIn(PlatformRole.PLATFORM_ADMIN, MANAGE))).andExpect(status().isNotFound());
        mvc.perform(get("/app/access/roles/bad%20code").session(signIn(PlatformRole.PLATFORM_ADMIN, MANAGE))).andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("Permission catalogue: grouped by module, read-only (no forms), filters validated against real modules")
    void catalogue() throws Exception {
        String html = body(get("/app/access/permissions").session(signIn(PlatformRole.PLATFORM_ADMIN, MANAGE))
                .param("module", "SCHOOL").param("scope", "PLATFORM"));
        assertThat(html).contains("data-module=\"ACCESS_CONTROL\"", "data-module=\"SCHOOL\"", "data-permission=\"SCHOOL_READ\"", "Critical");
        assertThat(html.substring(html.indexOf("<main"), html.indexOf("</main>"))).doesNotContain("method=\"post\"");
        ArgumentCaptor<AccessManagementViews.PermissionCriteria> c = ArgumentCaptor.forClass(AccessManagementViews.PermissionCriteria.class);
        verify(access).permissions(c.capture(), any());
        assertThat(c.getValue()).isEqualTo(new AccessManagementViews.PermissionCriteria(null, "SCHOOL", AccessPermission.PermissionScope.PLATFORM));
        body(get("/app/access/permissions").session(signIn(PlatformRole.PLATFORM_ADMIN, MANAGE)).param("module", "INVENTED"));
        verify(access, org.mockito.Mockito.times(2)).permissions(c.capture(), any());
        assertThat(c.getValue().module()).isNull();
    }

    @Test
    @DisplayName("Users, account access page, override list and effective access render")
    void userPages() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        assertThat(body(get("/app/access/users").session(session).param("type", "SCHOOL_OWNER")))
                .contains("data-user=\"USR-TARGET01\"", "href=\"/app/access/users/USR-TARGET01/effective\"");
        ArgumentCaptor<UserManagementViews.SearchCriteria> c = ArgumentCaptor.forClass(UserManagementViews.SearchCriteria.class);
        verify(access).users(c.capture(), any());
        assertThat(c.getValue().accountTypes()).isEmpty(); // school types are not offered

        String page = body(get(USER_PAGE).session(session));
        assertThat(page).contains("data-assignment=\"SUPPORT_DESK\"", "data-override=\"PAYMENT_READ\"", "Not needed", "by Ops Admin",
                "data-action=\"ASSIGN_ROLE\"", "data-action=\"REVOKE_ROLE\"", "data-action=\"SET_OVERRIDE\"",
                "data-action=\"REMOVE_OVERRIDE\"", "value=\"DENY\"", "data-section=\"user-history\"");
        assertThat(page).doesNotContain("data-assignment=\"PLATFORM_STAFF\"", "/roles/null/revoke");
        assertThat(page).contains("Valid until: 01 Jan 2027, 00:00 IST").doesNotContain("2026-12-31T18:30:00Z");
        assertThat(body(get("/app/access/overrides").session(session).param("effect", "deny")))
                .contains("data-override=\"PAYMENT_READ\"", "Deny", "Not needed");
        String effective = body(get(USER_PAGE + "/effective").session(session));
        assertThat(effective).contains("data-permission=\"SCHOOL_READ\"", "data-outcome=\"ALLOWED\"", "data-outcome=\"DENIED\"",
                "Deny override", "Roles: Support desk", "Assigned role", "Account type");
        assertThat(body(get(USER_PAGE + "/effective").session(session).param("show", "allowed")))
                .contains("SCHOOL_READ").doesNotContain("data-permission=\"PAYMENT_READ\"");
        mvc.perform(get("/app/access/users/NOBODY").session(session)).andExpect(status().isNotFound());
        mvc.perform(get("/app/access/users/../etc").session(session)).andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("Restricted account (own / higher authority): no controls, reason shown")
    void restrictedAccount() throws Exception {
        user("You cannot change your own access.");
        String html = body(get(USER_PAGE).session(signIn(PlatformRole.PLATFORM_ADMIN, MANAGE)));
        assertThat(html).contains("You cannot change your own access.").doesNotContain("data-action=\"ASSIGN_ROLE\"",
                "data-action=\"SET_OVERRIDE\"", "data-action=\"REMOVE_OVERRIDE\"");
    }

    // ================================================================== changes

    @Test
    @DisplayName("Create role: values passed through, scope limited to platform/community, refusals redisplay the form")
    void createRole() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        assertThat(body(get("/app/access/roles/new").session(session))).contains("value=\"PLATFORM\"", "value=\"COMMUNITY\"")
                .doesNotContain("value=\"SCHOOL\"");
        when(access.createRole(any())).thenReturn("SUPPORT_DESK");
        mvc.perform(post("/app/access/roles").with(csrf()).session(session).param("code", "support_desk").param("name", "Support")
                        .param("scope", "PLATFORM"))
                .andExpect(redirectedUrl(ROLE_PAGE));
        verify(access).createRole(new AccessManagementViews.RoleCommand("support_desk", "Support", null, AccessScope.PLATFORM));

        assertThat(body(post("/app/access/roles").with(csrf()).session(session).param("code", "X_ROLE").param("name", "X")
                .param("scope", "SCHOOL"))).contains("Choose a platform or community scope.");
        when(access.createRole(any())).thenThrow(new BusinessException(ApiResponseCode.VALIDATION_ERROR, "That code is reserved for an account type."));
        assertThat(body(post("/app/access/roles").with(csrf()).session(session).param("code", "PLATFORM_ADMIN").param("name", "X")
                .param("scope", "PLATFORM"))).contains("That code is reserved for an account type.", "value=\"PLATFORM_ADMIN\"");
    }

    @Test
    @DisplayName("Role changes: ids from the server, version passed, refusals and conflicts become messages")
    void roleChanges() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        mvc.perform(post(ROLE_PAGE + "/edit").with(csrf()).session(session).param("name", "Desk").param("version", "3"))
                .andExpect(redirectedUrl(ROLE_PAGE)).andExpect(flash().attribute("flashSuccess", "Role details saved."));
        verify(access).renameRole(roleId, "Desk", null, 3);

        doThrow(new OptimisticLockingFailureException("v")).when(access).setRoleActive(roleId, false, 2);
        mvc.perform(post(ROLE_PAGE + "/status").with(csrf()).session(session).param("active", "false").param("version", "2"))
                .andExpect(redirectedUrl(ROLE_PAGE)).andExpect(flash().attributeExists("flashError"));
        mvc.perform(post(ROLE_PAGE + "/status").with(csrf()).session(session).param("active", "maybe"))
                .andExpect(flash().attribute("flashError", "Choose activate or deactivate."));

        when(access.addRolePermissions(eq(roleId), any())).thenReturn(1);
        mvc.perform(post(ROLE_PAGE + "/permissions").with(csrf()).session(session).param("permissionId", permissionId.toString()))
                .andExpect(flash().attribute("flashSuccess", "1 permission(s) added."));
        verify(access).addRolePermissions(roleId, Set.of(permissionId));
        mvc.perform(post(ROLE_PAGE + "/permissions").with(csrf()).session(session).param("permissionId", "ACCESS_CONTROL_MANAGE"))
                .andExpect(flash().attribute("flashError", "One of the chosen permissions was not recognised."));

        when(access.removeRolePermission(roleId, permissionId)).thenThrow(new AccessDeniedException(
                "Only a super user can remove critical permissions [ACCESS_CONTROL_MANAGE] from the system role SUPPORT_DESK."));
        mvc.perform(post(ROLE_PAGE + "/permissions/" + permissionId + "/remove").with(csrf()).session(session))
                .andExpect(redirectedUrl(ROLE_PAGE))
                .andExpect(flash().attribute("flashError",
                        "Only a super user can remove critical permissions [ACCESS_CONTROL_MANAGE] from the system role SUPPORT_DESK."));

        mvc.perform(post(ROLE_PAGE + "/delete").with(csrf()).session(session))
                .andExpect(redirectedUrl("/app/access/roles")).andExpect(flash().attribute("flashSuccess", "Role Support desk deleted."));
        verify(access).deleteRole(roleId);
    }

    @Test
    @DisplayName("Assign/revoke: role id and dates validated; account loaded by code, never from a form id")
    void assignments() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        when(access.assignRole(any(), any(), any(), any())).thenReturn("Support desk");
        String until = LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(10).toString();
        mvc.perform(post(USER_PAGE + "/roles").with(csrf()).session(session).param("roleId", roleId.toString())
                        .param("validUntil", until).param("notes", "Cover").param("userId", UUID.randomUUID().toString()))
                .andExpect(redirectedUrl(USER_PAGE)).andExpect(flash().attribute("flashSuccess", "Role Support desk assigned."));
        verify(access).assignRole(eq(targetId), eq(roleId),
                eq(LocalDate.parse(until).plusDays(1).atStartOfDay(ZoneId.of("Asia/Kolkata")).toInstant()), eq("Cover"));
        mvc.perform(post(USER_PAGE + "/roles").with(csrf()).session(session).param("roleId", "PLATFORM_SUPER_ADMIN"))
                .andExpect(flash().attribute("flashError", "Choose a role."));
        mvc.perform(post(USER_PAGE + "/roles").with(csrf()).session(session).param("roleId", roleId.toString()).param("validUntil", "soon"))
                .andExpect(flash().attribute("flashError", "Enter the end date as a calendar date."));

        when(access.revokeRole(targetId, assignmentId)).thenReturn("Support desk");
        mvc.perform(post(USER_PAGE + "/roles/" + assignmentId + "/revoke").with(csrf()).session(session))
                .andExpect(flash().attribute("flashSuccess", "Role Support desk revoked."));
        mvc.perform(post(USER_PAGE + "/roles/not-a-uuid/revoke").with(csrf()).session(session))
                .andExpect(flash().attributeExists("flashError"));
    }

    @Test
    @DisplayName("Overrides: GRANT/DENY with reason; forged effect or permission refused; refusals shown")
    void overrides() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        when(access.setOverride(any(), any(), any(), any(), any())).thenReturn("PAYMENT_READ");
        mvc.perform(post(USER_PAGE + "/overrides").with(csrf()).session(session).param("permissionId", permissionId.toString())
                        .param("effect", "DENY").param("reason", "Not needed"))
                .andExpect(redirectedUrl(USER_PAGE))
                .andExpect(flash().attribute("flashSuccess", "Permission PAYMENT_READ denied. It applies from the account's next request."));
        verify(access).setOverride(targetId, permissionId, UserPermissionOverride.Effect.DENY, "Not needed", null);

        for (String effect : List.of("ALLOW", "", "SUPER")) {
            mvc.perform(post(USER_PAGE + "/overrides").with(csrf()).session(session).param("permissionId", permissionId.toString())
                    .param("effect", effect).param("reason", "x")).andExpect(flash().attribute("flashError", "Choose a permission and GRANT or DENY."));
        }
        mvc.perform(post(USER_PAGE + "/overrides").with(csrf()).session(session).param("permissionId", permissionId.toString())
                .param("effect", "GRANT")).andExpect(flash().attribute("flashError", "Give a reason."));

        when(access.removeOverride(targetId, overrideId)).thenThrow(new AccessDeniedException(
                "Lifting a denial gives the permission back: you can only do that for a permission you hold (PAYMENT_READ)."));
        mvc.perform(post(USER_PAGE + "/overrides/" + overrideId + "/remove").with(csrf()).session(session))
                .andExpect(flash().attribute("flashError",
                        "Lifting a denial gives the permission back: you can only do that for a permission you hold (PAYMENT_READ)."));
        verify(access, never()).setOverride(any(), any(), eq(null), any(), any());
        verify(access, never()).setRoleActive(any(), anyBoolean(), anyLong());
    }

    // ================================================================== fixtures

    private String body(RequestBuilder request) throws Exception {
        return mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private AccessManagementViews.PermissionRow permission(String code, String module, boolean critical) {
        return new AccessManagementViews.PermissionRow(code.equals("ACCESS_CONTROL_MANAGE") ? permissionId : UUID.randomUUID(),
                code, code.toLowerCase(), "d", module, AccessPermission.PermissionScope.PLATFORM, true, null, 2, critical);
    }

    private AccessManagementViews.OverrideView overrideView() {
        return new AccessManagementViews.OverrideView(overrideId, USER, "Asha Rao", "PAYMENT_READ", "Read payments",
                UserPermissionOverride.Effect.DENY, "Not needed", "Ops Admin", Instant.now(), null, true);
    }

    private AccessManagementViews.UserSummary summary() {
        return new AccessManagementViews.UserSummary(targetId, USER, "Asha Rao", "asha@vidya.test", PlatformRole.PLATFORM_STAFF,
                AccessScope.PLATFORM, UserStatus.ACTIVE, false);
    }

    private void role(String restriction, boolean system, Set<String> protectedCodes) {
        List<AccessManagementViews.PermissionGroup> perms = List.of(new AccessManagementViews.PermissionGroup("ACCESS_CONTROL",
                List.of(permission("ACCESS_CONTROL_MANAGE", "ACCESS_CONTROL", true))));
        List<AccessManagementViews.PermissionGroup> addable = List.of(new AccessManagementViews.PermissionGroup("SCHOOL",
                List.of(permission("SCHOOL_READ", "SCHOOL", false))));
        when(access.role(ROLE)).thenReturn(Optional.of(new AccessManagementViews.RoleDetail(roleId, ROLE, "Support desk", "Answers schools",
                AccessScope.PLATFORM, true, system, false, 3, Instant.now(), Instant.now(), "Ops Admin", perms, 1, 2, false,
                restriction, restriction == null && !system, restriction == null, addable, protectedCodes,
                List.of(new AccessManagementViews.AuditEntry("UPDATE", "Ops Admin", Instant.now(), Map.of("permissionsAdded", "X"))))));
    }

    private void user(String restriction) {
        UUID actor = UUID.randomUUID();
        List<UserRoleResponse> roles = List.of(new UserRoleResponse(null, UUID.randomUUID(), "PLATFORM_STAFF", "Platform Staff",
                AccessScope.PLATFORM, null, true, true, true, null, null, "Account type", null, null), new UserRoleResponse(assignmentId, roleId, ROLE, "Support desk", AccessScope.PLATFORM,
                null, false, true, true, null, null, "Cover", actor, Instant.now()));
        when(access.user(USER)).thenReturn(Optional.of(new AccessManagementViews.UserAccess(summary(), restriction, roles,
                Map.of(actor, "Ops Admin"), List.of(overrideView()),
                restriction == null ? List.of(new AccessManagementViews.RoleOption(roleId, ROLE, "Support desk", AccessScope.PLATFORM, false)) : List.of(),
                restriction == null ? List.of(new AccessManagementViews.PermissionGroupOption("PAYMENT",
                        List.of(new AccessManagementViews.PermissionOption(permissionId, "PAYMENT_READ", "Read payments", "PAYMENT")))) : List.of(),
                List.of(new AccessManagementViews.AuditEntry("UPDATE", "Ops Admin", Instant.now(), Map.of("overrideSet", "PAYMENT_READ", "validUntil", "2026-12-31T18:30:00Z"))))));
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
