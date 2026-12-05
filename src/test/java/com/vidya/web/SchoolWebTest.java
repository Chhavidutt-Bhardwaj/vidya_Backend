package com.vidya.web;

import com.vidya.config.jackson.JacksonConfig;
import com.vidya.master.analytics.service.PlatformDashboardService;
import com.vidya.master.school.dto.CompleteSchoolProfileResponse;
import com.vidya.master.school.dto.SchoolBoardAffiliationResponse;
import com.vidya.master.school.dto.SchoolBranchResponse;
import com.vidya.master.school.dto.SchoolDocumentResponse;
import com.vidya.master.school.dto.SchoolResponse;
import com.vidya.master.school.dto.SchoolTenantSummary;
import com.vidya.master.school.entity.BoardAffiliationStatus;
import com.vidya.master.school.entity.BoardAffiliationType;
import com.vidya.master.school.entity.BranchStatus;
import com.vidya.master.school.entity.DocumentVerificationStatus;
import com.vidya.master.school.entity.SchoolBoard;
import com.vidya.master.school.entity.SchoolDocumentType;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.school.entity.SchoolType;
import com.vidya.master.school.service.SchoolDetailService;
import com.vidya.master.school.service.SchoolService;
import com.vidya.master.subscription.dto.SubscriptionSummary;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.master.subscription.service.SchoolSubscriptionService;
import com.vidya.master.tenant.entity.TenantStatus;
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
import com.vidya.web.app.school.SchoolPages;
import com.vidya.web.app.school.SchoolProfileWebController;
import com.vidya.web.app.school.SchoolViewHelper;
import com.vidya.web.app.school.SchoolWebController;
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
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * Step 3.3: School Management web pages through the real web security chain (session + CSRF), real
 * controllers, method security and Thymeleaf templates. Only the database-backed services are mocked.
 */
@WebMvcTest(controllers = {SchoolWebController.class, SchoolProfileWebController.class, WebNotFoundController.class})
@Import({WebSecurityConfig.class, WebSessionManager.class, WebNavigation.class, SecurityConfig.class,
        CustomAuthenticationEntryPoint.class, CustomAccessDeniedHandler.class, JacksonConfig.class,
        SchoolPages.class, SchoolViewHelper.class})
class SchoolWebTest {

    private static final String EMAIL = "ops@vidya.test";
    private static final String CODE = "SCH-DELHI001";
    /** A Super Admin's effective access holds every active permission (resolved from the database). */
    private static final Set<String> ALL = Set.of("SCHOOL_READ", "SCHOOL_UPDATE", "TENANT_SUSPEND", "ONBOARDING_VERIFY",
            "SUBSCRIPTION_READ", "DASHBOARD_READ");

    @Autowired private MockMvc mvc;

    @MockitoBean private SchoolService schoolService;
    @MockitoBean private SchoolDetailService detailService;
    @MockitoBean private SchoolSubscriptionService subscriptionService;
    @MockitoBean private AuthService authService;
    @MockitoBean private SessionService sessionService;
    @MockitoBean private PlatformUserDetailsService userDetailsService;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private TenantRegistryService tenantRegistryService;
    @MockitoBean private TenantAuthorizationService tenantAuthorizationService;
    @MockitoBean private PlatformDashboardService platformDashboardService;

    private UUID userId;
    private UUID dbSessionId;
    private UUID schoolId;
    private SchoolResponse school;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        dbSessionId = UUID.randomUUID();
        schoolId = UUID.randomUUID();
        when(sessionService.find(dbSessionId)).thenReturn(Optional.of(mock(UserSession.class)));
        when(sessionService.validateAndTouch(dbSessionId, userId)).thenReturn(true);
        school = school(SchoolStatus.ACTIVE);
        when(schoolService.getSchoolByCode(CODE)).thenReturn(school);
        when(schoolService.getSchoolById(any())).thenReturn(school);
        Map<SchoolStatus, Long> counts = new EnumMap<>(SchoolStatus.class);
        counts.put(SchoolStatus.ACTIVE, 7L);
        counts.put(SchoolStatus.SUSPENDED, 2L);
        counts.put(SchoolStatus.DRAFT, 1L);
        when(schoolService.countSchoolsByStatus()).thenReturn(counts);
        when(schoolService.getAllSchools(any(Pageable.class), any(), any(), any()))
                .thenAnswer(i -> new PageImpl<>(List.of(school), i.getArgument(0), 1));
        when(schoolService.findTenantSummary(schoolId)).thenReturn(Optional.of(
                new SchoolTenantSummary("delhi_tenant", TenantStatus.ACTIVE, Instant.now(), null)));
        when(subscriptionService.getCurrentSubscriptions(any())).thenReturn(Map.of(schoolId,
                new SubscriptionSummary("SUB-1", "GROWTH", SubscriptionStatus.ACTIVE, LocalDate.now(), LocalDate.now().plusYears(1))));
        when(detailService.getCompleteSchoolProfile(schoolId)).thenReturn(profile());
    }

    private SchoolResponse school(SchoolStatus status) {
        SchoolBranchResponse main = branch("BR-MAIN0001", true, BranchStatus.ACTIVE);
        return new SchoolResponse(schoolId, CODE, null, "Delhi Heritage <b>School</b>", "Delhi Trust", "REG-1",
                SchoolBoard.CBSE, SchoolType.SENIOR_SECONDARY, "principal@dh.edu.in", "+911100000000",
                "javascript:alert(1)", status, Instant.now(), Instant.now(), 2, main);
    }

    private SchoolBranchResponse branch(String code, boolean main, BranchStatus status) {
        return new SchoolBranchResponse(UUID.randomUUID(), schoolId, CODE, code, main ? "Main Campus" : "East Campus",
                main, "Line 1", null, "New Delhi", "Delhi", "110001", "India", null, null, status, Instant.now(), Instant.now());
    }

    private CompleteSchoolProfileResponse profile() {
        return new CompleteSchoolProfileResponse(school, null,
                List.of(school.mainBranch(), branch("BR-EAST0002", false, BranchStatus.ACTIVE)),
                List.of(), List.of(),
                List.of(new SchoolBoardAffiliationResponse(UUID.randomUUID(), schoolId, BoardAffiliationType.CBSE, null,
                        "AFF-1", null, null, null, true, "data:text/html,boom", BoardAffiliationStatus.ACTIVE)),
                List.of(document(UUID.randomUUID(), "https://files.vidya.test/noc.pdf"),
                        document(UUID.randomUUID(), "javascript:alert(document.cookie)")));
    }

    private SchoolDocumentResponse document(UUID id, String url) {
        return new SchoolDocumentResponse(id, schoolId, SchoolDocumentType.values()[0], "Fire NOC", "N-1", url, 10L,
                "application/pdf", "Dept", null, null, DocumentVerificationStatus.PENDING, null, null, null);
    }

    // ================================================================== access

    @Test
    @DisplayName("Anonymous users are redirected to sign in")
    void anonymousRedirected() throws Exception {
        mvc.perform(get("/app/schools")).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login"));
        mvc.perform(get("/app/schools/" + CODE)).andExpect(status().is3xxRedirection());
        verifyNoInteractions(schoolService);
    }

    @Test
    @DisplayName("Super Admin sees the list with KPIs, rows, subscriptions and escaped names")
    void superAdminList() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);
        String html = mvc.perform(get("/app/schools").session(session))
                .andExpect(status().isOk()).andExpect(view().name("app/schools/list"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("data-kpi=\"total\"", "data-vd-count=\"10\"", "data-kpi=\"suspended\"",
                "data-kpi=\"archived\"", "data-kpi=\"pending\"", "data-kpi=\"verified\"", "All statuses",
                "data-school=\"" + CODE + "\"", "Main Campus", ">Active<",
                "data-nav=\"schools\"", "aria-current=\"page\"");
        assertThat(html).contains("Delhi Heritage &lt;b&gt;School&lt;/b&gt;").doesNotContain("<b>School</b>");
        assertThat(html).contains(">Subscription<");
    }

    @Test
    @DisplayName("Platform Admin without SUBSCRIPTION_READ: no subscription column and no subscription query")
    void listWithoutSubscriptionPermission() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, Set.of("SCHOOL_READ"), false);
        String html = mvc.perform(get("/app/schools").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(html).doesNotContain(">Subscription<");
        verifyNoInteractions(subscriptionService);
    }

    @Test
    @DisplayName("Platform staff without SCHOOL_READ gets the 403 page")
    void staffDenied() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_STAFF, Set.of(), false);
        mvc.perform(get("/app/schools").session(session)).andExpect(status().isForbidden());
        mvc.perform(get("/app/schools/" + CODE).session(session)).andExpect(status().isForbidden());
        verify(schoolService, never()).getAllSchools(any(), any(), any(), any());
    }

    @Test
    @DisplayName("School owner holding SCHOOL_READ/SCHOOL_UPDATE still cannot open platform school pages")
    void schoolAccountDenied() throws Exception {
        MockHttpSession session = signIn(PlatformRole.SCHOOL_OWNER, Set.of("SCHOOL_READ", "SCHOOL_UPDATE", "TENANT_SUSPEND"), false);
        mvc.perform(get("/app/schools").session(session).header("X-Tenant-ID", "greenvalley"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/app/schools/" + CODE + "/status").session(session).with(csrf())
                        .header("X-Tenant-ID", "greenvalley").param("status", "SUSPENDED").param("reason", "x"))
                .andExpect(status().isForbidden());
        verify(schoolService, never()).changeSchoolStatus(any(), any(), any());
    }

    @Test
    @DisplayName("Forged role header and permission parameters grant nothing")
    void forgedInputsIgnored() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_STAFF, Set.of(), false);
        mvc.perform(get("/app/schools").session(session)
                        .header("X-User-Role", "PLATFORM_SUPER_ADMIN").header("X-Permissions", "SCHOOL_READ")
                        .param("permission", "SCHOOL_READ").param("role", "PLATFORM_SUPER_ADMIN"))
                .andExpect(status().isForbidden());
    }

    // ================================================================== list query

    @Test
    @DisplayName("Search, filters, sort and page are parsed server-side; unknown values fall back safely")
    void listQueryParsing() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);
        mvc.perform(get("/app/schools").session(session).param("q", "  delhi ").param("status", "suspended")
                        .param("board", "NOPE").param("sort", "password; drop table").param("dir", "desc")
                        .param("page", "-4").param("size", "100000"))
                .andExpect(status().isOk());
        org.mockito.ArgumentCaptor<Pageable> pageable = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        verify(schoolService).getAllSchools(pageable.capture(), eq(SchoolStatus.SUSPENDED), isNull(), eq("delhi"));
        assertThat(pageable.getValue().getPageNumber()).isZero();
        assertThat(pageable.getValue().getPageSize()).isEqualTo(20);
        assertThat(pageable.getValue().getSort().getOrderFor("schoolName")).isNotNull();
        assertThat(pageable.getValue().getSort().getOrderFor("schoolName").isDescending()).isTrue();
    }

    @Test
    @DisplayName("Filtered list with no match shows the filtered empty state and Clear filters")
    void emptyFilteredState() throws Exception {
        when(schoolService.getAllSchools(any(Pageable.class), any(), any(), any()))
                .thenAnswer(i -> new PageImpl<>(List.of(), i.getArgument(0), 0));
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);
        String html = mvc.perform(get("/app/schools").session(session).param("q", "zzz"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(html).contains("No schools match these filters", "data-action=\"clear-filters\"");
    }

    // ================================================================== detail

    @Test
    @DisplayName("Detail page: tabs, tenant, allowed status actions; unsafe URLs are never links")
    void detailRendersSafely() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);
        String overview = mvc.perform(get("/app/schools/" + CODE).session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(overview).contains("data-tab=\"branches\"", "data-tab=\"subscription\"", "delhi_tenant",
                "data-action=\"status-SUSPENDED\"", "data-action=\"status-DEACTIVATED\"")
                .doesNotContain("data-action=\"status-ARCHIVED\"").doesNotContain("href=\"javascript:");

        String docs = mvc.perform(get("/app/schools/" + CODE).session(session).param("tab", "documents"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(docs).contains("href=\"https://files.vidya.test/noc.pdf\"", "data-unsafe-link")
                .doesNotContain("href=\"javascript:").contains("/verify\"", "/reject\"");

        String boards = mvc.perform(get("/app/schools/" + CODE).session(session).param("tab", "boards"))
                .andReturn().getResponse().getContentAsString();
        assertThat(boards).doesNotContain("href=\"data:").contains("data-unsafe-link");
    }

    @Test
    @DisplayName("Read-only platform admin sees no edit, status or verify actions")
    void readOnlyDetail() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, Set.of("SCHOOL_READ"), false);
        String html = mvc.perform(get("/app/schools/" + CODE).session(session).param("tab", "documents"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(html).doesNotContain("data-action=\"edit-school\"", "data-action=\"status-", "/verify\"")
                .doesNotContain("data-tab=\"subscription\"");
    }

    @Test
    @DisplayName("Unknown school code and malformed codes give the 404 page")
    void unknownSchool() throws Exception {
        when(schoolService.getSchoolByCode("SCH-NOPE")).thenThrow(
                new com.vidya.common.exception.ResourceNotFoundException("School", "SCH-NOPE"));
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);
        mvc.perform(get("/app/schools/SCH-NOPE").session(session)).andExpect(status().isNotFound());
        mvc.perform(get("/app/schools/..%2Fetc").session(session)).andExpect(status().is4xxClientError());
    }

    // ================================================================== status changes

    @Test
    @DisplayName("Status change without CSRF token is rejected")
    void statusNeedsCsrf() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);
        mvc.perform(post("/app/schools/" + CODE + "/status").session(session)
                        .param("status", "SUSPENDED").param("reason", "Unpaid"))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login?expired"));
        verify(schoolService, never()).changeSchoolStatus(any(), any(), any());
    }

    @Test
    @DisplayName("Suspension with reason calls the service and redirects with a message")
    void suspend() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);
        mvc.perform(post("/app/schools/" + CODE + "/status").session(session).with(csrf())
                        .param("status", "SUSPENDED").param("reason", " Unpaid invoices "))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/app/schools/" + CODE))
                .andExpect(flash().attributeExists("flashSuccess"));
        verify(schoolService).changeSchoolStatus(schoolId, SchoolStatus.SUSPENDED, "Unpaid invoices");
    }

    @Test
    @DisplayName("Suspension without reason, or a change outside the policy, is refused before the service")
    void refusedStatusChanges() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);
        mvc.perform(post("/app/schools/" + CODE + "/status").session(session).with(csrf()).param("status", "SUSPENDED"))
                .andExpect(status().is3xxRedirection()).andExpect(flash().attributeExists("flashError"));
        mvc.perform(post("/app/schools/" + CODE + "/status").session(session).with(csrf()).param("status", "ARCHIVED"))
                .andExpect(flash().attributeExists("flashError"));
        mvc.perform(post("/app/schools/" + CODE + "/status").session(session).with(csrf()).param("status", "HACKED"))
                .andExpect(flash().attributeExists("flashError"));
        verify(schoolService, never()).changeSchoolStatus(any(), any(), any());
    }

    @Test
    @DisplayName("SCHOOL_UPDATE without TENANT_SUSPEND cannot change status")
    void statusNeedsTenantSuspend() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, Set.of("SCHOOL_READ", "SCHOOL_UPDATE"), false);
        mvc.perform(post("/app/schools/" + CODE + "/status").session(session).with(csrf())
                        .param("status", "SUSPENDED").param("reason", "x"))
                .andExpect(status().isForbidden());
        verify(schoolService, never()).changeSchoolStatus(any(), any(), any());
    }

    // ================================================================== documents

    @Test
    @DisplayName("Verifier identity comes from the session; a forged verifier id is ignored")
    void verifyUsesPrincipal() throws Exception {
        UUID documentId = UUID.randomUUID();
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);
        mvc.perform(post("/app/schools/" + CODE + "/documents/" + documentId + "/verify").session(session).with(csrf())
                        .param("verifiedByUserId", UUID.randomUUID().toString()).param("userId", UUID.randomUUID().toString()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/app/schools/" + CODE + "?tab=documents"));
        verify(detailService).verifyDocument(schoolId, documentId, userId);
    }

    @Test
    @DisplayName("Document verification needs ONBOARDING_VERIFY")
    void verifyNeedsPermission() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, Set.of("SCHOOL_READ", "SCHOOL_UPDATE"), false);
        mvc.perform(post("/app/schools/" + CODE + "/documents/" + UUID.randomUUID() + "/reject").session(session)
                        .with(csrf()).param("reason", "Blurry"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(detailService);
    }

    @Test
    @DisplayName("A document of another school shows a not-found message, not a change")
    void foreignDocument() throws Exception {
        UUID documentId = UUID.randomUUID();
        when(detailService.rejectDocument(eq(schoolId), eq(documentId), eq(userId), anyString()))
                .thenThrow(new com.vidya.common.exception.ResourceNotFoundException("SchoolDocument", documentId));
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);
        mvc.perform(post("/app/schools/" + CODE + "/documents/" + documentId + "/reject").session(session).with(csrf())
                        .param("reason", "Blurry"))
                .andExpect(flash().attribute("flashError", "That document was not found for this school."));
    }

    // ================================================================== profile editing

    @Test
    @DisplayName("Edit form renders with current values; invalid input re-renders with inline errors")
    void editValidation() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);
        String form = mvc.perform(get("/app/schools/" + CODE + "/edit").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(form).contains("name=\"schoolName\"", "name=\"_csrf\"", "principal@dh.edu.in");

        String invalid = mvc.perform(post("/app/schools/" + CODE + "/edit").session(session).with(csrf())
                        .param("schoolName", "").param("email", "not-an-email").param("website", "javascript:alert(1)"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(invalid).contains("School name is required", "School email must be valid",
                "Website must start with http:// or https://", "is-invalid");
        verify(schoolService, never()).updateSchool(any(), any());
    }

    @Test
    @DisplayName("Valid edit saves through the service (only form fields are bound) and redirects")
    void editSaves() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);
        mvc.perform(post("/app/schools/" + CODE + "/edit").session(session).with(csrf())
                        .param("schoolName", "Delhi Heritage").param("email", "a@b.in").param("board", "CBSE")
                        .param("status", "ARCHIVED").param("id", UUID.randomUUID().toString()))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/app/schools/" + CODE));
        org.mockito.ArgumentCaptor<com.vidya.master.school.dto.UpdateSchoolRequest> request =
                org.mockito.ArgumentCaptor.forClass(com.vidya.master.school.dto.UpdateSchoolRequest.class);
        verify(schoolService).updateSchool(eq(schoolId), request.capture());
        assertThat(request.getValue().schoolName()).isEqualTo("Delhi Heritage");
        assertThat(request.getValue().board()).isEqualTo(SchoolBoard.CBSE);
        verify(schoolService, never()).changeSchoolStatus(any(), any(), any());
    }

    @Test
    @DisplayName("Read-only users cannot post profile changes")
    void editNeedsSchoolUpdate() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, Set.of("SCHOOL_READ"), false);
        mvc.perform(post("/app/schools/" + CODE + "/edit").session(session).with(csrf())
                        .param("schoolName", "X").param("email", "a@b.in"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/app/schools/" + CODE + "/contacts/" + UUID.randomUUID() + "/delete").session(session).with(csrf()))
                .andExpect(status().isForbidden());
        verify(schoolService, never()).updateSchool(any(), any());
        verifyNoInteractions(detailService);
    }

    @Test
    @DisplayName("Branch actions resolve the code with a query scoped to this school; the main branch stays active")
    void branchStatus() throws Exception {
        stubBranchLookups();
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);

        mvc.perform(post("/app/schools/" + CODE + "/branches/BR-OTHER999/status").session(session).with(csrf())
                        .param("status", "INACTIVE"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/app/schools/" + CODE + "/branches/BR-MAIN0001/status").session(session).with(csrf())
                        .param("status", "INACTIVE"))
                .andExpect(flash().attributeExists("flashError"));
        verify(schoolService, never()).updateBranch(any(), any(), any());

        mvc.perform(post("/app/schools/" + CODE + "/branches/BR-EAST0002/status").session(session).with(csrf())
                        .param("status", "INACTIVE"))
                .andExpect(flash().attribute("flashSuccess", "Branch deactivated."));
        verify(schoolService).updateBranch(eq(schoolId), any(),
                org.mockito.ArgumentMatchers.argThat(r -> r.status() == BranchStatus.INACTIVE));
    }

    @Test
    @DisplayName("Contact with a branch code from another school gets a field error")
    void contactForeignBranch() throws Exception {
        stubBranchLookups();
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);
        String html = mvc.perform(post("/app/schools/" + CODE + "/contacts").session(session).with(csrf())
                        .param("contactType", "PRINCIPAL").param("fullName", "A B").param("email", "a@b.in")
                        .param("phone", "+911234567890").param("branchCode", "BR-OTHER999"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(html).contains("Choose one of this school&#39;s branches");
        verify(detailService, never()).addContact(any(), any());
    }

    @Test
    @DisplayName("Branch status: expected failures become a flash message on the Branches tab, without internal details")
    void branchStatusExpectedFailures() throws Exception {
        stubBranchLookups();
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);
        String branchesTab = "/app/schools/" + CODE + "?tab=branches";

        // Three attempts, three different expected failures.
        when(schoolService.updateBranch(eq(schoolId), any(), any())).thenThrow(
                new com.vidya.common.exception.BusinessException("This branch has active enrolments"),
                new com.vidya.common.exception.ResourceNotFoundException("SchoolBranch", UUID.randomUUID()),
                new org.springframework.dao.DataIntegrityViolationException("duplicate key value violates uq_secret_index"));

        mvc.perform(post("/app/schools/" + CODE + "/branches/BR-EAST0002/status").session(session).with(csrf())
                        .param("status", "INACTIVE"))
                .andExpect(redirectedUrl(branchesTab))
                .andExpect(flash().attribute("flashError", "This branch has active enrolments"));

        mvc.perform(post("/app/schools/" + CODE + "/branches/BR-EAST0002/status").session(session).with(csrf())
                        .param("status", "INACTIVE"))
                .andExpect(redirectedUrl(branchesTab))
                .andExpect(flash().attribute("flashError", "That branch no longer exists for this school."));

        org.springframework.test.web.servlet.MvcResult db = mvc.perform(post("/app/schools/" + CODE + "/branches/BR-EAST0002/status").session(session)
                        .with(csrf()).param("status", "INACTIVE"))
                .andExpect(redirectedUrl(branchesTab)).andReturn();
        assertThat((String) db.getFlashMap().get("flashError"))
                .contains("could not be updated").doesNotContain("duplicate").doesNotContain("uq_secret_index");
    }

    @Test
    @DisplayName("Branch status: an unexpected programming error is not swallowed (500 page, no details shown)")
    void branchStatusUnexpectedErrorPropagates() throws Exception {
        stubBranchLookups();
        MockHttpSession session = signIn(PlatformRole.PLATFORM_SUPER_ADMIN, ALL, true);
        when(schoolService.updateBranch(eq(schoolId), any(), any()))
                .thenThrow(new IllegalStateException("bug: mapper returned null for internal-field-xyz"));
        org.springframework.test.web.servlet.MvcResult r = mvc.perform(post("/app/schools/" + CODE + "/branches/BR-EAST0002/status").session(session)
                        .with(csrf()).param("status", "INACTIVE"))
                .andExpect(status().isInternalServerError()).andReturn();
        assertThat(r.getFlashMap().containsKey("flashSuccess")).isFalse();
        assertThat(r.getResponse().getContentAsString()).doesNotContain("internal-field-xyz").doesNotContain("IllegalState");
    }

    // ================================================================== helpers

    /** Branch lookups go through the school-scoped query; unknown codes (other schools') are not found. */
    private void stubBranchLookups() {
        when(schoolService.getSchoolBranches(eq(schoolId), any())).thenReturn(new PageImpl<>(
                profile().branches(), PageRequest.of(0, 500), 2));
        when(schoolService.findBranchByCode(eq(schoolId), anyString())).thenReturn(Optional.empty());
        for (var b : profile().branches()) {
            when(schoolService.findBranchByCode(schoolId, b.branchCode())).thenReturn(Optional.of(b));
        }
    }

    private MockHttpSession signIn(PlatformRole role, Set<String> permissions, boolean superUser) {
        boolean schoolAccount = role.getScope().isSchoolBound();
        UUID ownSchool = schoolAccount ? UUID.randomUUID() : null;
        PlatformUser user = mock(PlatformUser.class);
        when(user.getId()).thenReturn(userId);
        when(user.getEmail()).thenReturn(EMAIL);
        when(user.getPlatformRole()).thenReturn(role);
        when(user.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(user.getSchoolId()).thenReturn(ownSchool);
        EffectiveAccess access = new EffectiveAccess(userId, role, role.getScope(), ownSchool,
                Set.of(role.name()), Set.of(role.name()), permissions, Set.of(), superUser, Instant.now());
        PlatformUserDetails principal = new PlatformUserDetails(user, schoolAccount ? "greenvalley" : null,
                access, dbSessionId);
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
