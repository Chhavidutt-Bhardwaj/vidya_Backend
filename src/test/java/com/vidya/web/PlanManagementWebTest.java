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
 * Step 3.7: Subscription plan pages through the real web security chain (session + CSRF), method security, the
 * real controller and Thymeleaf templates. The service is mocked; its rules and database behaviour are covered by
 * {@code PlanManagementPostgresIntegrationTest}.
 */
@WebMvcTest(controllers = {PlanWebController.class, WebNotFoundController.class})
@Import({WebSecurityConfig.class, WebSessionManager.class, WebNavigation.class, SecurityConfig.class,
        CustomAuthenticationEntryPoint.class, CustomAccessDeniedHandler.class, JacksonConfig.class,
        SchoolViewHelper.class, PlanViewHelper.class})
class PlanManagementWebTest {

    private static final String EMAIL = "ops@vidya.test";
    private static final Set<String> MANAGE = Set.of("SUBSCRIPTION_MANAGE");

    @Autowired private MockMvc mvc;

    @MockitoBean private PlatformPlanManagementService plans;
    @MockitoBean private AuthService authService;
    @MockitoBean private SessionService sessionService;
    @MockitoBean private PlatformUserDetailsService userDetailsService;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private TenantRegistryService tenantRegistryService;
    @MockitoBean private TenantAuthorizationService tenantAuthorizationService;
    @MockitoBean private PlatformDashboardService platformDashboardService;

    private UUID userId;
    private UUID dbSessionId;
    private UUID draftId;
    private UUID activeId;
    private UUID olderId;
    private UUID featureId;
    private UUID inactiveFeatureId;
    private UUID schoolId;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        dbSessionId = UUID.randomUUID();
        draftId = UUID.randomUUID();
        activeId = UUID.randomUUID();
        olderId = UUID.randomUUID();
        featureId = UUID.randomUUID();
        inactiveFeatureId = UUID.randomUUID();
        schoolId = UUID.randomUUID();
        when(sessionService.find(dbSessionId)).thenReturn(Optional.of(mock(UserSession.class)));
        when(sessionService.validateAndTouch(dbSessionId, userId)).thenReturn(true);
        Map<PlanStatus, Long> counts = new EnumMap<>(PlanStatus.class);
        counts.put(PlanStatus.ACTIVE, 3L);
        counts.put(PlanStatus.DRAFT, 1L);
        when(plans.overview()).thenReturn(new PlanManagementViews.Overview(counts));
        when(plans.plans(any(), any(Pageable.class))).thenAnswer(i -> new PageImpl<>(List.of(
                row(activeId, "GROWTH", 1, PlanStatus.ACTIVE, 4), row(draftId, "GROWTH", 2, PlanStatus.DRAFT, 0)),
                i.getArgument(1), 2));
        when(plans.featureCatalog()).thenReturn(List.of(new PlanManagementViews.CatalogGroup("STUDENT_MANAGEMENT", List.of(
                new PlanManagementViews.FeatureOption(featureId, "STUDENT_MANAGEMENT", "Student Management", null, FeatureCategory.CORE, true),
                new PlanManagementViews.FeatureOption(inactiveFeatureId, "TRANSPORT", "Transport", null, FeatureCategory.CORE, false)))));
        when(plans.plan(draftId)).thenReturn(Optional.of(detail(draftId, 2, PlanStatus.DRAFT, 0, null)));
        when(plans.plan(activeId)).thenReturn(Optional.of(detail(activeId, 1, PlanStatus.ACTIVE, 4,
                "Published plan versions are never changed, so every school keeps the terms it subscribed to.")));
        when(plans.customPlanContext("SCH-1")).thenReturn(Optional.of(new PlanManagementViews.CustomPlanContext(
                new PlanManagementViews.SchoolRef(schoolId, "SCH-1", "Green Valley School"),
                List.of(new VersionRow(olderId, 1, "Green Valley custom", PlanStatus.ACTIVE, BillingCycle.ANNUAL,
                        new BigDecimal("30000.00"), "INR", LocalDate.now(), null, 1)))));
    }

    // ================================================================== access

    private List<String> pages() {
        return List.of("/app/plans", "/app/plans/new", "/app/plans/custom/new", "/app/plans/" + draftId,
                "/app/plans/" + draftId + "/edit", "/app/plans/compare?ids=" + draftId + "&ids=" + activeId);
    }

    @Test
    @DisplayName("Anonymous visitors are sent to sign-in; nothing is loaded or changed")
    void anonymous() throws Exception {
        for (String path : pages()) {
            mvc.perform(get(path)).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login"));
        }
        mvc.perform(post("/app/plans/" + draftId + "/publish").with(csrf()).param("version", "0"))
                .andExpect(status().is3xxRedirection());
        verifyNoInteractions(plans);
    }

    @Test
    @DisplayName("School and community accounts are refused even with SUBSCRIPTION_MANAGE")
    void nonPlatformAccountsRefused() throws Exception {
        for (PlatformRole role : List.of(PlatformRole.SCHOOL_OWNER, PlatformRole.SCHOOL_ADMIN, PlatformRole.ACCOUNTS,
                PlatformRole.COMMUNITY_ADMIN, PlatformRole.FIELD_AGENT)) {
            MockHttpSession session = signIn(role, Set.of("SUBSCRIPTION_MANAGE", "SUBSCRIPTION_READ"));
            for (String path : pages()) {
                assertThat(mvc.perform(get(path).session(session)).andReturn().getResponse().getStatus())
                        .as(role + " " + path).isEqualTo(403);
            }
            for (String path : List.of("/app/plans", "/app/plans/custom", "/app/plans/" + draftId,
                    "/app/plans/" + draftId + "/publish", "/app/plans/" + activeId + "/deprecate",
                    "/app/plans/" + activeId + "/new-version")) {
                assertThat(mvc.perform(post(path).with(csrf()).session(session).param("version", "0")
                        .param("name", "X").param("price", "1").param("cycle", "MONTHLY").param("code", "X"))
                        .andReturn().getResponse().getStatus()).as(role + " POST " + path).isEqualTo(403);
            }
        }
        verifyNoInteractions(plans);
    }

    @Test
    @DisplayName("Platform accounts need SUBSCRIPTION_MANAGE: the school-scoped SUBSCRIPTION_READ is not enough")
    void platformWithoutManageRefused() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, Set.of("SUBSCRIPTION_READ", "SCHOOL_READ"));
        for (String path : pages()) {
            assertThat(mvc.perform(get(path).session(session)).andReturn().getResponse().getStatus()).as(path).isEqualTo(403);
        }
        assertThat(mvc.perform(post("/app/plans/" + draftId + "/publish").with(csrf()).session(session).param("version", "0"))
                .andReturn().getResponse().getStatus()).isEqualTo(403);
        verifyNoInteractions(plans);
    }

    @Test
    @DisplayName("Posts without a CSRF token change nothing")
    void csrfRequired() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        for (String path : List.of("/app/plans", "/app/plans/custom", "/app/plans/" + draftId,
                "/app/plans/" + draftId + "/publish", "/app/plans/" + activeId + "/deprecate",
                "/app/plans/" + activeId + "/new-version")) {
            int code = mvc.perform(post(path).session(session).param("version", "0")).andReturn().getResponse().getStatus();
            assertThat(code).as(path).isIn(302, 403);
        }
        verify(plans, never()).publish(any(), any(), anyBoolean());
        verify(plans, never()).deprecate(any(), any());
        verify(plans, never()).createVersion(any());
        verify(plans, never()).createPlan(any(), any());
        verify(plans, never()).createCustomPlan(any(), any(), anyBoolean());
        verify(plans, never()).updateDraft(any(), anyLong(), any());
    }

    // ================================================================== directory

    @Test
    @DisplayName("Directory: counts, rows, filters, sorting, compare checkboxes and the sidebar route")
    void directory() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        String html = page(session, "/app/plans?q=grow&status=ACTIVE&cycle=MONTHLY&tier=PRO&kind=STANDARD&sort=price&dir=desc&size=50");
        assertThat(html).contains("data-plan=\"GROWTH-v1\"", "data-plan=\"GROWTH-v2\"", "data-kpi=\"ACTIVE\"",
                "data-action=\"create-plan\"", "data-action=\"create-custom-plan\"", "form=\"vd-compare\"",
                "data-action=\"compare\"", "INR 4,999.00", "per month", "4 in use", "Clear filters",
                "href=\"/app/plans\"", "data-nav=\"subscriptions\"");
        ArgumentCaptor<PlanManagementViews.Criteria> criteria = ArgumentCaptor.forClass(PlanManagementViews.Criteria.class);
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(plans).plans(criteria.capture(), pageable.capture());
        assertThat(criteria.getValue()).isEqualTo(new PlanManagementViews.Criteria("grow", PlanStatus.ACTIVE,
                BillingCycle.MONTHLY, PlanTier.PRO, false));
        assertThat(pageable.getValue().getPageSize()).isEqualTo(50);
        assertThat(pageable.getValue().getSort().getOrderFor("basePrice").isDescending()).isTrue();
    }

    @Test
    @DisplayName("Directory: unknown filter and sort values are ignored; empty and error states render")
    void directoryStates() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        page(session, "/app/plans?status=BOGUS&sort=password&size=9999&page=-4");
        ArgumentCaptor<PlanManagementViews.Criteria> criteria = ArgumentCaptor.forClass(PlanManagementViews.Criteria.class);
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(plans).plans(criteria.capture(), pageable.capture());
        assertThat(criteria.getValue()).isEqualTo(new PlanManagementViews.Criteria(null, null, null, null, null));
        assertThat(pageable.getValue().getPageNumber()).isZero();
        assertThat(pageable.getValue().getPageSize()).isEqualTo(20);
        assertThat(pageable.getValue().getSort().getOrderFor("planCode").isAscending()).isTrue();

        when(plans.plans(any(), any(Pageable.class))).thenAnswer(i -> new PageImpl<>(List.of(), i.getArgument(1), 0));
        assertThat(page(session, "/app/plans?q=zzz")).contains("No plan versions match these filters.");
        when(plans.plans(any(), any(Pageable.class))).thenThrow(new DataAccessResourceFailureException("down"));
        assertThat(page(session, "/app/plans")).contains("data-state=\"error\"");
    }

    // ================================================================== plan page

    @Test
    @DisplayName("Draft page: edit and publish (dialog lists older active versions, deprecation ticked by default)")
    void draftPage() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        String html = page(session, "/app/plans/" + draftId);
        assertThat(html).contains("data-action=\"EDIT_DRAFT\"", "data-action=\"PUBLISH\"", "id=\"vd-plan-publish\"",
                "data-field=\"older-active\"", "name=\"deprecateOlder\" value=\"true\" id=\"vd-dep-older\" checked",
                "name=\"version\" value=\"7\"", "Student Management", "Limit: 500", "data-section=\"versions\"",
                "Features added: STUDENT_MANAGEMENT");
        assertThat(html).doesNotContain("data-action=\"DEPRECATE\"", "data-action=\"NEW_VERSION\"", "data-field=\"edit-restriction\"");
    }

    @Test
    @DisplayName("Active, subscribed page: no edit or publish; deprecate and new-version dialogs explain that subscriptions keep their terms")
    void activePage() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        String html = page(session, "/app/plans/" + activeId);
        assertThat(html).contains("data-field=\"edit-restriction\"", "data-action=\"DEPRECATE\"", "data-action=\"NEW_VERSION\"",
                "id=\"vd-plan-deprecate\"", "id=\"vd-plan-version\"", "4 subscription(s) use this version. They keep it",
                "stays exactly as it is", "data-subscription=\"SUB-1\"", "Green Valley School");
        assertThat(html).doesNotContain("data-action=\"EDIT_DRAFT\"", "data-action=\"PUBLISH\"", "id=\"vd-plan-publish\"");
    }

    @Test
    @DisplayName("Unknown or malformed plan ids are 404 pages")
    void notFound() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        when(plans.plan(any())).thenReturn(Optional.empty());
        assertThat(mvc.perform(get("/app/plans/" + UUID.randomUUID()).session(session)).andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mvc.perform(get("/app/plans/not-a-uuid").session(session)).andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mvc.perform(post("/app/plans/not-a-uuid/publish").with(csrf()).session(session).param("version", "1"))
                .andReturn().getResponse().getStatus()).isEqualTo(404);
    }

    // ================================================================== changes

    @Test
    @DisplayName("Publish posts the version lock and the checkbox; unticked leaves older versions active")
    void publish() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        when(plans.publish(draftId, 7L, true)).thenReturn("GROWTH v2 published. Deprecated v1; their subscriptions are unchanged.");
        mvc.perform(post("/app/plans/" + draftId + "/publish").with(csrf()).session(session).param("version", "7").param("deprecateOlder", "true"))
                .andExpect(redirectedUrl("/app/plans/" + draftId))
                .andExpect(flash().attribute("flashSuccess", "GROWTH v2 published. Deprecated v1; their subscriptions are unchanged."));
        when(plans.publish(draftId, 7L, false)).thenReturn("GROWTH v2 published. v1 stay active.");
        mvc.perform(post("/app/plans/" + draftId + "/publish").with(csrf()).session(session).param("version", "7"))
                .andExpect(flash().attribute("flashSuccess", "GROWTH v2 published. v1 stay active."));
        // a missing version (stale or forged form) changes nothing
        mvc.perform(post("/app/plans/" + draftId + "/publish").with(csrf()).session(session))
                .andExpect(flash().attributeExists("flashError"));
        verify(plans, never()).publish(eq(draftId), eq(null), anyBoolean());
        // refusals become messages
        when(plans.publish(draftId, 8L, true)).thenThrow(new InvalidStateTransitionException("SubscriptionPlan", "ACTIVE", "ACTIVE"));
        mvc.perform(post("/app/plans/" + draftId + "/publish").with(csrf()).session(session).param("version", "8").param("deprecateOlder", "true"))
                .andExpect(flash().attribute("flashError", "That change no longer applies to this version. The page shows its current status."));
        when(plans.publish(draftId, 9L, true)).thenThrow(new ObjectOptimisticLockingFailureException("SubscriptionPlan", draftId));
        mvc.perform(post("/app/plans/" + draftId + "/publish").with(csrf()).session(session).param("version", "9").param("deprecateOlder", "true"))
                .andExpect(flash().attribute("flashError",
                        "Someone else changed this plan at the same time, so nothing was saved. Check the current state and try again."));
    }

    @Test
    @DisplayName("Deprecate and create-new-version")
    void deprecateAndNewVersion() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        mvc.perform(post("/app/plans/" + activeId + "/deprecate").with(csrf()).session(session).param("version", "3"))
                .andExpect(redirectedUrl("/app/plans/" + activeId)).andExpect(flash().attributeExists("flashSuccess"));
        verify(plans).deprecate(activeId, 3L);

        UUID created = UUID.randomUUID();
        when(plans.createVersion(activeId)).thenReturn(created);
        mvc.perform(post("/app/plans/" + activeId + "/new-version").with(csrf()).session(session))
                .andExpect(redirectedUrl("/app/plans/" + created + "/edit"));
        when(plans.createVersion(draftId)).thenThrow(new BusinessException("PLAN_DRAFT_EXISTS", "Version 3 of GROWTH is already a draft."));
        mvc.perform(post("/app/plans/" + draftId + "/new-version").with(csrf()).session(session))
                .andExpect(redirectedUrl("/app/plans/" + draftId))
                .andExpect(flash().attribute("flashError", "Version 3 of GROWTH is already a draft."));
    }

    @Test
    @DisplayName("New plan: the form lists the catalogue (inactive features disabled); terms and limits are parsed and sent")
    void createPlan() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        String form = page(session, "/app/plans/new");
        assertThat(form).contains("name=\"code\"", "name=\"feature\"", "Inactive", "data-section=\"entitlements\"");
        assertThat(form).containsPattern("value=\"" + inactiveFeatureId + "\"[^>]*disabled");

        UUID created = UUID.randomUUID();
        when(plans.createPlan(eq("growth_annual"), any())).thenReturn(created);
        mvc.perform(post("/app/plans").with(csrf()).session(session).param("code", "growth_annual").param("name", "Growth")
                        .param("price", "12,000.50").param("cycle", "ANNUAL").param("currency", "INR").param("trialDays", "14")
                        .param("tier", "PRO").param("effectiveFrom", "2027-01-01").param("feature", featureId.toString())
                        .param("limit_" + featureId, "500").param("status", "ACTIVE"))
                .andExpect(redirectedUrl("/app/plans/" + created));
        ArgumentCaptor<PlanTerms> terms = ArgumentCaptor.forClass(PlanTerms.class);
        verify(plans).createPlan(eq("growth_annual"), terms.capture());
        assertThat(terms.getValue()).isEqualTo(new PlanTerms("Growth", null, BillingCycle.ANNUAL, new BigDecimal("12000.50"),
                "INR", 14, PlanTier.PRO, LocalDate.of(2027, 1, 1),
                List.of(new PlanManagementViews.EntitlementCommand(featureId, 500))));
    }

    @Test
    @DisplayName("New plan: unparseable input and service refusals re-render the form with the values kept")
    void createPlanErrors() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        String html = mvc.perform(post("/app/plans").with(csrf()).session(session).param("code", "GROWTH").param("name", "Growth")
                .param("price", "lots").param("cycle", "MONTHLY")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(html).contains("data-field=\"form-error\"", "Enter the price as a number", "value=\"Growth\"");
        html = mvc.perform(post("/app/plans").with(csrf()).session(session).param("code", "GROWTH").param("name", "Growth")
                .param("price", "1").param("cycle", "MONTHLY").param("feature", featureId.toString()).param("limit_" + featureId, "many"))
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("Enter usage limits as whole numbers");
        verify(plans, never()).createPlan(any(), any());

        when(plans.createPlan(eq("GROWTH"), any())).thenThrow(new BusinessException("PLAN_VALIDATION",
                "Feature TRANSPORT is inactive in the catalogue and cannot be added to a plan."));
        html = mvc.perform(post("/app/plans").with(csrf()).session(session).param("code", "GROWTH").param("name", "Growth")
                .param("price", "1").param("cycle", "MONTHLY").param("feature", inactiveFeatureId.toString()))
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("Feature TRANSPORT is inactive in the catalogue");
    }

    @Test
    @DisplayName("Edit: only an editable draft opens the form; the save sends the version lock")
    void editDraft() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        String form = page(session, "/app/plans/" + draftId + "/edit");
        assertThat(form).contains("name=\"version\" value=\"7\"", "value=\"4999.00\"", "GROWTH v2");
        assertThat(form).containsPattern("value=\"" + featureId + "\"[^>]*checked");

        mvc.perform(get("/app/plans/" + activeId + "/edit").session(session))
                .andExpect(redirectedUrl("/app/plans/" + activeId)).andExpect(flash().attributeExists("flashError"));

        mvc.perform(post("/app/plans/" + draftId).with(csrf()).session(session).param("version", "7").param("name", "Growth 2")
                        .param("price", "5999").param("cycle", "MONTHLY").param("currency", "INR").param("tier", "PRO"))
                .andExpect(redirectedUrl("/app/plans/" + draftId)).andExpect(flash().attribute("flashSuccess", "Draft saved."));
        verify(plans).updateDraft(eq(draftId), eq(7L), any());
    }

    @Test
    @DisplayName("Custom plan: find the school, confirm in a dialog (immediate publish, older plans listed, ticked), then create")
    void customPlan() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        assertThat(page(session, "/app/plans/custom/new")).doesNotContain("id=\"vd-plan-form\"");
        when(plans.customPlanContext("NOPE")).thenReturn(Optional.empty());
        assertThat(page(session, "/app/plans/custom/new?school=NOPE")).contains("data-field=\"school-error\"");
        String html = page(session, "/app/plans/custom/new?school=SCH-1");
        assertThat(html).contains("Green Valley School", "data-vd-confirm=\"#vd-custom-confirm\"", "id=\"vd-custom-confirm\"",
                "published immediately", "id=\"vd-dep-custom\" form=\"vd-plan-form\" checked", "data-field=\"active-custom-plans\"")
                .doesNotContain("name=\"tier\"", "name=\"effectiveFrom\"");

        UUID created = UUID.randomUUID();
        when(plans.createCustomPlan(eq(schoolId), any(), eq(true))).thenReturn(created);
        mvc.perform(post("/app/plans/custom").with(csrf()).session(session).param("schoolId", schoolId.toString())
                        .param("schoolCode", "SCH-1").param("name", "Green Valley 2027").param("price", "28000").param("cycle", "ANNUAL")
                        .param("tier", "MAX").param("deprecateOlder", "true"))
                .andExpect(redirectedUrl("/app/plans/" + created));
        ArgumentCaptor<PlanTerms> terms = ArgumentCaptor.forClass(PlanTerms.class);
        verify(plans).createCustomPlan(eq(schoolId), terms.capture(), eq(true));
        assertThat(terms.getValue().tier()).as("a forged tier is ignored").isEqualTo(PlanTier.CUSTOM);

        // a school id that does not belong to the school code shown is refused
        html = mvc.perform(post("/app/plans/custom").with(csrf()).session(session).param("schoolId", UUID.randomUUID().toString())
                .param("schoolCode", "SCH-1").param("name", "X").param("price", "1").param("cycle", "ANNUAL"))
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("The school changed.");
        verify(plans).createCustomPlan(any(), any(), anyBoolean());
    }

    @Test
    @DisplayName("Compare: two to four versions; otherwise back to the directory with a message")
    void compare() throws Exception {
        MockHttpSession session = signIn(PlatformRole.PLATFORM_ADMIN, MANAGE);
        mvc.perform(get("/app/plans/compare?ids=" + draftId).session(session))
                .andExpect(redirectedUrl("/app/plans")).andExpect(flash().attributeExists("flashError"));
        when(plans.compare(List.of(activeId, draftId))).thenReturn(new PlanManagementViews.Comparison(
                List.of(row(activeId, "GROWTH", 1, PlanStatus.ACTIVE, 4), row(draftId, "GROWTH", 2, PlanStatus.DRAFT, 0)),
                List.of(new PlanManagementViews.CompareRow("STUDENT_MANAGEMENT", "STUDENT_MANAGEMENT", "Student Management", true,
                        List.of(new PlanManagementViews.CompareCell(true, true, null), new PlanManagementViews.CompareCell(true, true, 500))))));
        String html = page(session, "/app/plans/compare?ids=" + activeId + "&ids=" + draftId + "&ids=junk");
        assertThat(html).contains("data-section=\"compare\"", "data-plan=\"GROWTH-v1\"", "data-plan=\"GROWTH-v2\"",
                "is-different", "Up to 500", "Student management");
    }

    // ================================================================== fixtures

    private String page(MockHttpSession session, String path) throws Exception {
        MvcResult r = mvc.perform(get(path).session(session)).andReturn();
        assertThat(r.getResponse().getStatus()).as(path).isEqualTo(200);
        return r.getResponse().getContentAsString();
    }

    private static PlanManagementViews.PlanRow row(UUID id, String code, int version, PlanStatus status, long subs) {
        return new PlanManagementViews.PlanRow(id, code, version, "Growth", status, BillingCycle.MONTHLY, new BigDecimal("4999.00"),
                "INR", 14, PlanTier.PRO, false, null, 7, subs, subs, LocalDate.now(), null, Instant.now());
    }

    private PlanDetail detail(UUID id, int version, PlanStatus status, long subs, String restriction) {
        Map<SubscriptionStatus, Long> usage = new EnumMap<>(SubscriptionStatus.class);
        if (subs > 0) {
            usage.put(SubscriptionStatus.ACTIVE, subs);
        }
        List<VersionRow> versions = List.of(
                new VersionRow(draftId, 2, "Growth", PlanStatus.DRAFT, BillingCycle.MONTHLY, new BigDecimal("4999.00"), "INR", LocalDate.now(), null, 0),
                new VersionRow(activeId, 1, "Growth", PlanStatus.ACTIVE, BillingCycle.MONTHLY, new BigDecimal("4999.00"), "INR", LocalDate.now(), null, 4));
        List<VersionRow> olderActive = status == PlanStatus.DRAFT ? List.of(versions.get(1)) : List.of();
        return new PlanDetail(id, "GROWTH", version, "Growth", "For growing schools", status, BillingCycle.MONTHLY,
                new BigDecimal("4999.00"), "INR", 14, PlanTier.PRO, false, null, LocalDate.now(), null, 7L, Instant.now(),
                "Ops Admin", Instant.now(), "Ops Admin",
                List.of(new PlanManagementViews.ModuleGroup("STUDENT_MANAGEMENT", List.of(new PlanManagementViews.Entitlement(featureId,
                        "STUDENT_MANAGEMENT", "Student Management", null, FeatureCategory.CORE, true, 500, true)))),
                1, usage, subs,
                subs == 0 ? List.of() : List.of(new PlanManagementViews.SubscriptionRow("SUB-1", "SCH-1", "Green Valley School",
                        SubscriptionStatus.ACTIVE, LocalDate.now(), LocalDate.now().plusMonths(1), new BigDecimal("5898.82"), "INR")),
                versions, olderActive, null, restriction,
                List.of(new AuditEntry("CREATE", "Ops Admin", Instant.now(), Map.of("featuresAdded", "STUDENT_MANAGEMENT"))));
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
