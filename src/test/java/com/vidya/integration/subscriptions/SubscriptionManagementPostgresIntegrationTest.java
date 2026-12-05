package com.vidya.integration.subscriptions;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.master.subscription.dto.SubscribeSchoolRequest;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.PlanTier;
import com.vidya.master.subscription.management.PlanManagementViews;
import com.vidya.master.subscription.management.SubscriptionManagementViews;
import com.vidya.master.subscription.management.SubscriptionManagementViews.SubscribeCommand;
import com.vidya.master.subscription.management.PlanManagementViews.EntitlementCommand;
import com.vidya.master.subscription.management.PlanManagementViews.PlanTerms;
import com.vidya.master.subscription.management.PlatformPlanManagementService;
import com.vidya.master.subscription.service.SchoolSubscriptionService;
import com.vidya.master.subscription.service.SubscriptionEntitlementService;
import com.vidya.security.access.service.EffectiveAccessService;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.jwt.JwtTokenProvider;
import com.vidya.security.repository.PlatformUserRepository;
import com.vidya.security.service.PlatformUserDetailsService;
import com.vidya.security.session.service.SessionService;
import com.vidya.tenant.datasource.CredentialResolver;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Step 3.8: School Subscription Management end to end against PostgreSQL and Redis containers (real sign-in, database
 * permissions, method security, the real services, REST and web endpoints, the audit log). Every plan, school,
 * subscription and account is created by the test in throw-away containers.
 *
 * <p>Harness copied from the Step 3.7 test: against PostgreSQL and Redis containers: real sign-in (form and
 * JWT), permissions from the database, method security, the real services, the {@code /api/v1/subscription-plans}
 * endpoints, the {@code /app/plans} pages, school subscriptions made through the real subscription service, the
 * entitlement service and the audit log. Every plan, school and account is created by the test in throw-away
 * containers.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@Testcontainers
class SubscriptionManagementPostgresIntegrationTest {

    private static final String PASSWORD = "Password@123";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("vidya_master").withUsername("postgres").withPassword("postgres");

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("vidya.datasource.master.url", POSTGRES::getJdbcUrl);
        r.add("vidya.datasource.master.username", () -> "postgres");
        r.add("vidya.datasource.master.password", () -> "postgres");
        r.add("vidya.provisioning.admin.url",
                () -> "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/postgres");
        r.add("vidya.provisioning.admin.username", () -> "postgres");
        r.add("vidya.provisioning.admin.password", () -> "postgres");
        r.add("vidya.provisioning.tenant-db.host", POSTGRES::getHost);
        r.add("vidya.provisioning.tenant-db.port", () -> POSTGRES.getMappedPort(5432));
        r.add("vidya.redis.host", REDIS::getHost);
        r.add("vidya.redis.port", () -> REDIS.getMappedPort(6379));
        r.add("spring.data.redis.host", REDIS::getHost);
        r.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        r.add("vidya.security.jwt.secret", () -> "step-3-8-subscription-management-integration-secret-256-bits!");
    }

    @TestConfiguration
    static class TestCredentialsConfig {
        @Bean
        @Primary
        CredentialResolver testCredentialResolver() {
            Map<String, String> values = Map.of("TENANT_DB_USER", "vidya_tenant_app", "TENANT_DB_PASS", "tenant_app_pw");
            return key -> {
                String value = values.get(key);
                if (value == null) {
                    throw new IllegalStateException("Unknown credential reference " + key);
                }
                return value;
            };
        }
    }

    @Autowired private WebApplicationContext context;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private SessionService sessionService;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private PlatformUserRepository userRepository;
    @Autowired private EffectiveAccessService effectiveAccessService;
    @Autowired private PlatformUserDetailsService userDetailsService;
    @Autowired private PlatformPlanManagementService plans;
    @Autowired private SchoolSubscriptionService subscriptionService;
    @Autowired private SubscriptionEntitlementService entitlementService;
    @Autowired private com.vidya.master.subscription.management.PlatformSubscriptionManagementService subs;
    @Autowired private com.vidya.master.workflow.service.SchoolOnboardingWorkflowService onboarding;
    @Autowired @Qualifier("masterDataSource") private DataSource masterDataSource;
    @Autowired @Qualifier("masterEntityManagerFactory") private EntityManagerFactory masterEmf;
    @Autowired @Qualifier("masterTransactionManager") private PlatformTransactionManager masterTx;

    private MockMvc mvc;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private String passwordHash;
    private PlatformUser admin;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class),
                        context.getBean(com.vidya.tenant.resolver.TenantResolutionFilter.class))
                .build();
        jdbc = new JdbcTemplate(masterDataSource);
        tx = new TransactionTemplate(masterTx);
        if (passwordHash == null) {
            passwordHash = passwordEncoder.encode(PASSWORD);
        }
        admin = user(PlatformRole.PLATFORM_ADMIN);
    }

    // ================================================================== access

    @Test
    @DisplayName("REST and web changes: school and community accounts are refused even with a SUBSCRIPTION_MANAGE override; platform users need the permission; reads are unchanged")
    void accessRules() throws Exception {
        UUID plan = activePlan("1000.00");
        UUID schoolA = school("ACC");
        UUID schoolB = school("ACC");
        UUID subA = legacy(schoolA, plan, "ACTIVE", 20);
        PlatformUser community = user(PlatformRole.COMMUNITY_ADMIN);
        PlatformUser owner = user(PlatformRole.SCHOOL_OWNER);
        override(community, "SUBSCRIPTION_MANAGE", "GRANT");
        override(owner, "SUBSCRIPTION_MANAGE", "GRANT");
        PlatformUser staff = user(PlatformRole.PLATFORM_STAFF);
        Map<String, Object> before = row(subA);
        String forged = "{\"schoolId\":\"" + schoolA + "\",\"planId\":\"" + plan + "\",\"autoRenew\":true,\"isTrial\":false}";

        assertThat(status(json(post("/api/v1/schools/" + schoolB + "/subscriptions"), forged), null)).isEqualTo(401);
        for (PlatformUser u : List.of(community, owner, staff)) {
            String t = token(u);
            assertThat(status(json(post("/api/v1/schools/" + schoolB + "/subscriptions"), forged), t)).as(u.getEmail()).isEqualTo(403);
            assertThat(status(post("/api/v1/schools/" + schoolA + "/subscriptions/" + subA + "/cancel"), t)).isEqualTo(403);
            assertThat(status(json(put("/api/v1/schools/" + schoolA + "/subscriptions/feature-overrides"),
                    "{\"featureCode\":\"ATTENDANCE\",\"isEnabled\":true}"), t)).isEqualTo(403);
            assertThat(status(delete("/api/v1/schools/" + schoolA + "/subscriptions/feature-overrides/ATTENDANCE"), t)).isEqualTo(403);
        }
        // web: pages and changes
        for (PlatformUser u : List.of(community, owner)) {
            MockHttpSession web = webLogin(u);
            assertThat(mvc.perform(get("/app/subscriptions").session(web)).andReturn().getResponse().getStatus()).isEqualTo(403);
            assertThat(mvc.perform(get("/app/subscriptions/" + subA).session(web)).andReturn().getResponse().getStatus()).isEqualTo(403);
            assertThat(mvc.perform(post("/app/subscriptions/" + subA + "/cancel").with(csrf()).session(web)
                    .param("version", "0").param("reason", "forged")).andReturn().getResponse().getStatus()).isEqualTo(403);
        }
        MockHttpSession staffWeb = webLogin(staff);
        assertThat(mvc.perform(post("/app/subscriptions/" + subA + "/cancel").with(csrf()).session(staffWeb)
                .param("version", "0").param("reason", "forged")).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(get("/app/subscriptions/new").session(staffWeb)).andReturn().getResponse().getStatus()).isEqualTo(403);

        assertThat(row(subA)).isEqualTo(before);
        assertThat(count("SELECT COUNT(*) FROM school_subscription WHERE school_id = '" + schoolB + "'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM school_subscription_feature_override WHERE school_id = '" + schoolA + "'")).isZero();

        // school-level reads keep working for the school's own staff, and only for their school
        legacy(owner.getSchoolId(), plan, "ACTIVE", 20);
        String ownerToken = token(owner);
        assertThat(status(get("/api/v1/schools/" + owner.getSchoolId() + "/subscriptions/active"), ownerToken)).isEqualTo(200);
        assertThat(status(get("/api/v1/schools/" + owner.getSchoolId() + "/subscriptions"), ownerToken)).isEqualTo(200);
        assertThat(status(get("/api/v1/schools/" + owner.getSchoolId() + "/subscriptions/entitlements"), ownerToken)).isEqualTo(200);
        assertThat(status(get("/api/v1/schools/" + schoolA + "/subscriptions/active"), ownerToken)).isEqualTo(403);

        // the platform admin succeeds; the school always comes from the URL, never from the body
        String adminToken = token(admin);
        assertThat(status(json(post("/api/v1/schools/" + schoolB + "/subscriptions"), forged), adminToken)).isEqualTo(201);
        assertThat(currentCount(schoolB)).isEqualTo(1);
        assertThat(row(subA)).isEqualTo(before);
        // the platform admin's override change is audited with the actor
        assertThat(status(json(put("/api/v1/schools/" + schoolB + "/subscriptions/feature-overrides"),
                "{\"featureCode\":\"ATTENDANCE\",\"isEnabled\":true}"), adminToken)).isEqualTo(200);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'SCHOOL_FEATURE_OVERRIDE' AND entity_id = '" + schoolB
                + "' AND performed_by = '" + admin.getId() + "'")).isEqualTo(1);
        assertThat(status(delete("/api/v1/schools/" + schoolB + "/subscriptions/feature-overrides/ATTENDANCE"), adminToken)).isEqualTo(200);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'SCHOOL_FEATURE_OVERRIDE' AND entity_id = '" + schoolB
                + "' AND action = 'DELETE'")).isEqualTo(1);
    }

    @Test
    @DisplayName("A subscription is changed only through its own school's URL; another school's is answered as not found")
    void crossSchool() throws Exception {
        UUID plan = activePlan("1000.00");
        UUID schoolA = school("XS");
        UUID schoolB = school("XS");
        UUID subA = legacy(schoolA, plan, "ACTIVE", 20);
        Map<String, Object> before = row(subA);
        String t = token(admin);
        assertThat(status(post("/api/v1/schools/" + schoolB + "/subscriptions/" + subA + "/cancel"), t)).isEqualTo(404);
        assertThat(row(subA)).isEqualTo(before);
        assertThat(status(post("/api/v1/schools/" + schoolA + "/subscriptions/" + subA + "/cancel"), t)).isEqualTo(200);
        assertThat(statusOf(subA)).isEqualTo("CANCELLED");
    }

    @Test
    @DisplayName("Web forms: CSRF is required, a stale version changes nothing, and amounts always come from the server")
    void webForms() throws Exception {
        UUID plan = activePlan("1000.00");
        UUID school = school("WEB");
        String code = schoolCode(school);
        MockHttpSession web = webLogin(admin);

        String lookup = page(web, "/app/subscriptions/new?school=" + code);
        assertThat(lookup).contains("data-plan=\"").contains("value=\"" + plan + "\"");
        String review = page(web, "/app/subscriptions/new?school=" + code + "&review=1&plan=" + plan + "&discount=100&discountReason=Pilot");
        assertThat(review).contains("data-field=\"preview-total\">INR 1,062.00");
        String noReason = page(web, "/app/subscriptions/new?school=" + code + "&review=1&plan=" + plan + "&discount=100");
        assertThat(noReason).contains("data-field=\"form-error\"").doesNotContain("data-field=\"preview-total\"");

        // without the CSRF token the existing web security answers with a redirect to /login?expired and saves nothing
        assertThat(mvc.perform(post("/app/subscriptions").session(web).param("schoolId", school.toString()).param("plan", plan.toString()))
                .andReturn().getResponse().getRedirectedUrl()).isEqualTo("/login?expired");
        assertThat(currentCount(school)).isZero();

        MvcResult created = mvc.perform(post("/app/subscriptions").with(csrf()).session(web).param("schoolId", school.toString())
                .param("school", code).param("plan", plan.toString()).param("discount", "100").param("discountReason", "Pilot")
                .param("autoRenew", "true")).andReturn();
        UUID id = jdbc.queryForObject("SELECT id FROM school_subscription WHERE school_id = ?", UUID.class, school);
        assertThat(created.getResponse().getRedirectedUrl()).isEqualTo("/app/subscriptions/" + id);
        assertThat(row(id).get("final_amount")).isEqualTo(new BigDecimal("1062.00"));
        assertThat(row(id).get("discount_amount")).isEqualTo(new BigDecimal("100.00"));
        String detail = page(web, "/app/subscriptions/" + id);
        assertThat(detail).contains("data-field=\"discount-reason\">Pilot").contains("href=\"/app/plans/" + plan + "\"");

        // stale version: nothing changes
        mvc.perform(post("/app/subscriptions/" + id + "/cancel").with(csrf()).session(web).param("version", "99").param("reason", "x")).andReturn();
        assertThat(statusOf(id)).isEqualTo("ACTIVE");
        // missing reason: nothing changes
        mvc.perform(post("/app/subscriptions/" + id + "/cancel").with(csrf()).session(web).param("version", String.valueOf(subVersion(id)))).andReturn();
        assertThat(statusOf(id)).isEqualTo("ACTIVE");
        mvc.perform(post("/app/subscriptions/" + id + "/suspend").with(csrf()).session(web).param("version", String.valueOf(subVersion(id)))
                .param("reason", "Unpaid")).andReturn();
        assertThat(statusOf(id)).isEqualTo("SUSPENDED");
        mvc.perform(post("/app/subscriptions/" + id + "/reactivate").with(csrf()).session(web).param("version", String.valueOf(subVersion(id)))).andReturn();
        assertThat(statusOf(id)).isEqualTo("ACTIVE");
        mvc.perform(post("/app/subscriptions/" + id + "/overrides").with(csrf()).session(web).param("featureCode", "FEES")
                .param("enabled", "false").param("notes", "Paused")).andReturn();
        assertThat(count("SELECT COUNT(*) FROM school_subscription_feature_override WHERE school_id = '" + school + "' AND is_enabled = false")).isEqualTo(1);
        mvc.perform(post("/app/subscriptions/" + id + "/cancel").with(csrf()).session(web).param("version", String.valueOf(subVersion(id)))
                .param("reason", "Closed")).andReturn();
        assertThat(statusOf(id)).isEqualTo("CANCELLED");
        assertThat(row(id).get("final_amount")).isEqualTo(new BigDecimal("1062.00"));
        // list page and its filters render
        String list = page(web, "/app/subscriptions?q=" + code + "&status=CANCELLED&cycle=MONTHLY&plan=" + planCode(plan));
        assertThat(list).contains("data-subscription=\"");
        for (String report : List.of("PAST_END", "TRIAL_ENDED", "ENDING_SOON")) {
            page(web, "/app/subscriptions?report=" + report);
        }
    }

    // ================================================================== existing data

    @Test
    @DisplayName("Existing rows (draft plan, duplicates) are reported, never changed, and block new subscriptions for that school")
    void existingDataAndDuplicates() throws Exception {
        UUID draft = as(admin, () -> plans.createPlan(code(), terms("10.00", BillingCycle.MONTHLY, 0)));
        UUID active = activePlan("1000.00");
        UUID school = school("DUP");
        UUID s1 = legacy(school, draft, "ACTIVE", 20);
        UUID s2 = legacy(school, active, "TRIAL", 5);
        List<Map<String, Object>> before = rows(school);

        List<SubscriptionManagementViews.Duplicate> dups = as(admin, () -> subs.duplicates());
        assertThat(dups).anySatisfy(d -> {
            assertThat(d.school().id()).isEqualTo(school);
            assertThat(d.subscriptions()).extracting(SubscriptionManagementViews.Row::id).containsExactlyInAnyOrder(s1, s2);
        });
        assertThatThrownBy(() -> as(admin, () -> subs.create(school, cmd(active)))).isInstanceOf(BusinessException.class)
                .hasMessageContaining("current subscriptions");
        // the TRIAL is inside its renewal window, so it is refused only because of the duplicates
        assertThatThrownBy(() -> as(admin, () -> subs.renew(s2, subVersion(s2), null, null))).isInstanceOf(BusinessException.class)
                .hasMessageContaining("current subscriptions");
        assertThatThrownBy(() -> as(admin, () -> subs.renew(s1, subVersion(s1), null, null))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> as(admin, () -> subs.changePlan(s1, subVersion(s1), cmd(active), "x"))).isInstanceOf(BusinessException.class);
        // the legacy draft-plan row still grants its school's entitlements: nothing is re-validated
        assertThat(entitlementService.getSchoolEntitlements(school)).isNotNull();
        MockHttpSession web = webLogin(admin);
        assertThat(page(web, "/app/subscriptions")).contains("data-duplicate=\"" + schoolCode(school) + "\"");
        assertThat(page(web, "/app/subscriptions/" + s1)).contains("data-field=\"duplicates\"");
        assertThat(rows(school)).isEqualTo(before);
    }

    @Test
    @DisplayName("Concurrent subscribe for one school: at most one current subscription")
    void concurrentSubscribe() throws Exception {
        UUID plan = activePlan("1000.00");
        UUID school = school("CC");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Object>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        return as(admin, () -> subs.create(school, cmd(plan)));
                    } catch (RuntimeException ex) {
                        return ex;
                    }
                }));
            }
            start.countDown();
            long ok = 0;
            for (Future<Object> f : results) {
                Object r = f.get(60, TimeUnit.SECONDS);
                if (r instanceof UUID) {
                    ok++;
                } else {
                    assertThat(r).isInstanceOf(BusinessException.class);
                }
            }
            assertThat(ok).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(currentCount(school)).isEqualTo(1);
    }

    // ================================================================== onboarding

    @Test
    @DisplayName("Onboarding: a changed plan before payment cancels the unpaid subscription in the same transaction; a paid one is never cancelled")
    void onboardingReplacement() {
        UUID a = activePlan("1000.00");
        UUID b = activePlan("2000.00");
        UUID draft = as(admin, () -> plans.createPlan(code(), terms("10.00", BillingCycle.MONTHLY, 0)));
        UUID school = school("ONB");
        UUID onb = UUID.randomUUID();
        write("INSERT INTO school_onboarding (id, onboarding_code, school_id, status) VALUES (?, ?, ?, 'VERIFIED')",
                onb, "ONB-IT-" + shortId().toUpperCase(), school);

        as(admin, () -> onboarding.selectPlan(onb, selection(a)));
        UUID subA = jdbc.queryForObject("SELECT id FROM school_subscription WHERE school_id = ? AND plan_id = ?", UUID.class, school, a);
        assertThat(statusOf(subA)).isEqualTo("ACTIVE");
        // payment initiated but not completed: re-selection is allowed
        write("UPDATE school_onboarding SET status = 'PAYMENT_PENDING' WHERE id = ?", onb);

        // a refused selection rolls back the cancellation of the earlier subscription
        assertThatThrownBy(() -> as(admin, () -> onboarding.selectPlan(onb, selection(draft)))).isInstanceOf(BusinessException.class);
        assertThat(statusOf(subA)).isEqualTo("ACTIVE");
        assertThat(currentCount(school)).isEqualTo(1);

        as(admin, () -> onboarding.selectPlan(onb, selection(b)));
        UUID subB = jdbc.queryForObject("SELECT id FROM school_subscription WHERE school_id = ? AND plan_id = ?", UUID.class, school, b);
        assertThat(statusOf(subA)).isEqualTo("CANCELLED");
        assertThat(statusOf(subB)).isEqualTo("ACTIVE");
        assertThat(currentCount(school)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'SCHOOL_SUBSCRIPTION' AND entity_id = '" + subA
                + "' AND action = 'STATUS_CHANGE'")).isEqualTo(1);

        // paid: never cancelled automatically
        write("UPDATE school_onboarding SET status = 'PAYMENT_PENDING' WHERE id = ?", onb);
        write("INSERT INTO payment_transaction (transaction_code, school_id, subscription_id, onboarding_id, amount, status, "
                + "payment_provider, idempotency_key) VALUES (?, ?, ?, ?, 2360.00, 'SUCCESS', 'MANUAL', ?)",
                "TXN-IT-" + shortId(), school, subB, onb, "IT-" + UUID.randomUUID());
        Map<String, Object> paid = row(subB);
        assertThatThrownBy(() -> as(admin, () -> onboarding.selectPlan(onb, selection(a)))).isInstanceOf(BusinessException.class)
                .hasMessageContaining("already been paid");
        assertThat(row(subB)).isEqualTo(paid);
        assertThat(currentCount(school)).isEqualTo(1);
    }

    // ================================================================== renewal and change plan

    @Test
    @DisplayName("Renewal creates a new row on the same version (DEPRECATED allowed) and keeps the old terms; ARCHIVED and out-of-window are refused")
    void renewal() {
        UUID plan = activePlan("1000.00");
        UUID school = school("REN");
        UUID old = legacy(school, plan, "ACTIVE", 10);
        Map<String, Object> before = row(old);
        as(admin, () -> {
            plans.deprecate(plan, version(plan));
            return null;
        });
        UUID renewed = as(admin, () -> subs.renew(old, subVersion(old), new BigDecimal("100"), "Loyalty"));

        Map<String, Object> next = row(renewed);
        assertThat(next.get("plan_id")).isEqualTo(plan);
        assertThat(next.get("status")).isEqualTo("ACTIVE");
        assertThat(next.get("start_date").toString()).isEqualTo(before.get("end_date").toString());
        assertThat(next.get("final_amount")).isEqualTo(new BigDecimal("1062.00"));
        Map<String, Object> after = row(old);
        assertThat(after.get("status")).isEqualTo("EXPIRED");
        for (String col : List.of("plan_id", "plan_code", "plan_version", "start_date", "end_date", "billing_cycle", "base_amount",
                "discount_amount", "tax_amount", "final_amount", "currency", "trial_end_date")) {
            assertThat(after.get(col)).as(col).isEqualTo(before.get(col));
        }
        assertThat(currentCount(school)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'SCHOOL_SUBSCRIPTION' AND entity_id = '" + renewed
                + "' AND action = 'CREATE' AND new_value->>'renewedFrom' IS NOT NULL AND new_value->>'discountReason' = 'Loyalty' AND performed_by = '"
                + admin.getId() + "'")).isEqualTo(1);

        UUID archivedPlan = activePlan("500.00");
        UUID school2 = school("REN");
        UUID onArchived = legacy(school2, archivedPlan, "ACTIVE", 10);
        write("UPDATE subscription_plan SET status = 'ARCHIVED' WHERE id = ?", archivedPlan);
        Map<String, Object> archivedBefore = row(onArchived);
        assertThatThrownBy(() -> as(admin, () -> subs.renew(onArchived, subVersion(onArchived), null, null)))
                .isInstanceOf(BusinessException.class).hasMessageContaining("ARCHIVED");
        assertThat(row(onArchived)).isEqualTo(archivedBefore);
        assertThat(rows(school2)).hasSize(1);

        UUID farPlan = activePlan("700.00");
        UUID school3 = school("REN");
        UUID far = legacy(school3, farPlan, "ACTIVE", 90);
        assertThatThrownBy(() -> as(admin, () -> subs.renew(far, subVersion(far), null, null))).isInstanceOf(BusinessException.class);
        assertThat(rows(school3)).hasSize(1);
    }

    @Test
    @DisplayName("Change plan cancels and replaces in one transaction; a refused target or a stale page changes nothing")
    void changePlan() {
        UUID p1 = activePlan("1000.00");
        UUID p2 = activePlan("2000.00");
        UUID other = school("CP");
        UUID foreignCustom = as(admin, () -> plans.createCustomPlan(other, terms("10.00", BillingCycle.MONTHLY, 0), false));
        UUID school = school("CP");
        UUID s = as(admin, () -> subs.create(school, cmd(p1)));
        Map<String, Object> before = row(s);

        assertThatThrownBy(() -> as(admin, () -> subs.changePlan(s, subVersion(s), cmd(foreignCustom), "Upgrade")))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> as(admin, () -> subs.changePlan(s, subVersion(s) + 5, cmd(p2), "Upgrade")))
                .isInstanceOf(ObjectOptimisticLockingFailureException.class);
        assertThatThrownBy(() -> as(admin, () -> subs.changePlan(s, subVersion(s), cmd(p2), " ")))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> as(admin, () -> subs.changePlan(s, subVersion(s), cmd(p1), "Same")))
                .isInstanceOf(BusinessException.class);
        assertThat(row(s)).isEqualTo(before);
        assertThat(rows(school)).hasSize(1);

        UUID n = as(admin, () -> subs.changePlan(s, subVersion(s), cmd(p2), "Upgrade"));
        assertThat(statusOf(s)).isEqualTo("CANCELLED");
        assertThat(row(n).get("plan_id")).isEqualTo(p2);
        assertThat(row(n).get("final_amount")).isEqualTo(new BigDecimal("2360.00"));
        assertThat(currentCount(school)).isEqualTo(1);
        assertThat(row(s).get("final_amount")).isEqualTo(before.get("final_amount"));
    }

    // ================================================================== audit and pricing

    @Test
    @DisplayName("Every mutation is audited with the actor and the school/subscription; the quote equals the subscription amount")
    void auditAndQuote() {
        UUID plan = activePlan("1000.00");
        UUID p2 = activePlan("1500.00");
        UUID school = school("AUD");
        var quote = as(admin, () -> entitlementService.calculatePlanQuote(new com.vidya.master.subscription.dto.CalculatePlanQuoteRequest(
                null, null, List.of(), null, null, null, plan, new BigDecimal("250.00"), "Partner")));
        UUID s = as(admin, () -> subs.create(school, new SubscribeCommand(plan, false, true, new BigDecimal("250.00"), "Partner")));
        assertThat(row(s).get("final_amount")).isEqualTo(quote.netPayableAmount());
        assertThat(row(s).get("tax_amount")).isEqualTo(quote.taxAmount());

        as(admin, () -> { subs.suspend(s, subVersion(s), "Unpaid"); return null; });
        as(admin, () -> { subs.reactivate(s, subVersion(s), null); return null; });
        as(admin, () -> { subs.saveOverride(s, "FEES", false, null, "Paused"); return null; });
        as(admin, () -> { subs.saveOverride(s, "FEES", true, 5, "Back"); return null; });
        as(admin, () -> { subs.removeOverride(s, "FEES", "Done"); return null; });
        UUID n = as(admin, () -> subs.changePlan(s, subVersion(s), cmd(p2), "Upgrade"));
        as(admin, () -> { subs.cancel(n, subVersion(n), "Closed"); return null; });

        assertThat(actions("SCHOOL_SUBSCRIPTION", s)).containsExactlyInAnyOrder("CREATE", "STATUS_CHANGE", "STATUS_CHANGE", "STATUS_CHANGE", "UPDATE");
        assertThat(actions("SCHOOL_SUBSCRIPTION", n)).containsExactlyInAnyOrder("CREATE", "STATUS_CHANGE");
        assertThat(actions("SCHOOL_FEATURE_OVERRIDE", school)).containsExactlyInAnyOrder("CREATE", "UPDATE", "DELETE");
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_id IN ('" + s + "','" + n + "','" + school
                + "') AND (performed_by IS NULL OR performed_by <> '" + admin.getId() + "')")).isZero();
        assertThat(jdbc.queryForObject("SELECT new_value->>'discountReason' FROM audit_log WHERE entity_type = 'SCHOOL_SUBSCRIPTION' "
                + "AND entity_id = ? AND action = 'CREATE'", String.class, s)).isEqualTo("Partner");
        assertThat(jdbc.queryForObject("SELECT new_value->>'schoolId' FROM audit_log WHERE entity_type = 'SCHOOL_FEATURE_OVERRIDE' "
                + "AND entity_id = ? AND action = 'CREATE'", String.class, school)).isEqualTo(school.toString());
        // detail view shows the merged history
        SubscriptionManagementViews.SubscriptionDetail d = as(admin, () -> subs.subscription(s).orElseThrow());
        assertThat(d.history()).hasSizeGreaterThanOrEqualTo(8);
        assertThat(d.discountReason()).isEqualTo("Partner");
    }

    // ================================================================== N+1

    @Test
    @DisplayName("No N+1: directory and detail use the same number of statements for more rows")
    void constantQueries() throws Exception {
        String tag = "NQ" + shortId().toUpperCase();
        UUID plan = activePlan("1000.00");
        for (int i = 0; i < 20; i++) {
            legacy(school(tag), plan, "ACTIVE", 20);
        }
        UUID small = as(admin, () -> subs.create(school("NQD"), cmd(plan)));
        UUID large = as(admin, () -> subs.create(school("NQD"), cmd(plan)));
        as(admin, () -> { subs.saveOverride(small, "FEES", false, null, null); return null; });
        List<String> features = jdbc.queryForList("SELECT feature_code FROM subscription_feature WHERE status = 'ACTIVE' ORDER BY feature_code LIMIT 5", String.class);
        for (String f : features) {
            as(admin, () -> { subs.saveOverride(large, f, true, 3, "n"); return null; });
        }
        for (int i = 0; i < 5; i++) {
            write("INSERT INTO payment_transaction (transaction_code, school_id, subscription_id, amount, status, payment_provider, idempotency_key) "
                    + "SELECT ?, school_id, id, 10, 'FAILED', 'MANUAL', ? FROM school_subscription WHERE id = ?", "TXN-NQ-" + shortId() + i, "NQ-" + UUID.randomUUID(), large);
        }
        MockHttpSession web = webLogin(admin);
        Statistics stats = masterEmf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            listStatements(stats, web, tag, 10);
            long ten = listStatements(stats, web, tag, 10);
            long twenty = listStatements(stats, web, tag, 20);
            assertThat(twenty).as("directory statements for 20 rows vs 10").isEqualTo(ten);

            detailStatements(stats, web, small);
            long one = detailStatements(stats, web, small);
            long many = detailStatements(stats, web, large);
            assertThat(many).as("detail statements with 5 overrides and payments vs 1").isEqualTo(one);
        } finally {
            stats.setStatisticsEnabled(false);
        }
    }

    // ================================================================== fixtures

    private long listStatements(Statistics stats, MockHttpSession web, String tag, int size) throws Exception {
        stats.clear();
        String html = page(web, "/app/subscriptions?q=" + tag + "&size=" + size);
        assertThat(html.split("data-subscription=\"", -1).length - 1).isEqualTo(size);
        return stats.getPrepareStatementCount();
    }

    // ================================================================== Step 3.8 review corrections

    @Test
    @DisplayName("Add-ons: the quote refuses them (a subscription cannot store them); without add-ons quote and subscription match")
    void addonsAreNotQuoted() throws Exception {
        UUID plan = activePlan("1000.00");
        UUID school = school("ADD");
        String adminToken = token(admin);
        MvcResult refused = mvc.perform(json(post("/api/v1/subscription-plans/calculate-quote"),
                        "{\"planId\":\"" + plan + "\",\"selectedFeatureCodes\":[\"TRANSPORT\"]}")
                .header("Authorization", "Bearer " + adminToken)).andReturn();
        assertThat(refused.getResponse().getStatus()).isBetween(400, 499);
        assertThat(refused.getResponse().getContentAsString()).contains("Add-ons cannot be quoted");

        MvcResult ok = mvc.perform(json(post("/api/v1/subscription-plans/calculate-quote"),
                        "{\"planId\":\"" + plan + "\",\"selectedFeatureCodes\":[],\"discountAmount\":100,\"discountReason\":\"Pilot\"}")
                .header("Authorization", "Bearer " + adminToken)).andReturn();
        assertThat(ok.getResponse().getStatus()).isEqualTo(200);
        assertThat(ok.getResponse().getContentAsString()).contains("\"netPayableAmount\":1062.0");
        UUID s = as(admin, () -> subs.create(school, new SubscribeCommand(plan, false, true, new BigDecimal("100"), "Pilot")));
        assertThat(row(s).get("final_amount")).isEqualTo(new BigDecimal("1062.00"));
        assertThat(as(admin, () -> subs.preview(school, new SubscribeCommand(plan, false, true, new BigDecimal("100"), "Pilot"))).quote().total())
                .isEqualByComparingTo("1062.00");
    }

    @Test
    @DisplayName("Onboarding discounts: community and field roles are refused (even with a SUBSCRIPTION_MANAGE override) but can select without one; platform discounts need a reason and are audited")
    void onboardingDiscountAuthorization() {
        UUID plan = activePlan("1000.00");
        UUID school = school("OD");
        UUID community = UUID.randomUUID();
        write("INSERT INTO community (id, community_code, name, type) VALUES (?, ?, 'Discount test community', 'PARTNER')",
                community, "COM-IT-" + shortId().toUpperCase());
        PlatformUser agent = user(PlatformRole.FIELD_AGENT);
        PlatformUser communityAdmin = user(PlatformRole.COMMUNITY_ADMIN);
        for (PlatformUser u : List.of(agent, communityAdmin)) {
            write("INSERT INTO community_member (community_id, platform_user_id, member_code, legacy_role) VALUES (?, ?, ?, ?)",
                    community, u.getId(), "MEM-IT-" + shortId().toUpperCase(), u.getPlatformRole().name());
        }
        override(communityAdmin, "SUBSCRIPTION_MANAGE", "GRANT");
        UUID onb = UUID.randomUUID();
        String onbCode = "ONB-IT-" + shortId().toUpperCase();
        write("INSERT INTO school_onboarding (id, onboarding_code, school_id, community_id, status) VALUES (?, ?, ?, ?, 'VERIFIED')",
                onb, onbCode, school, community);
        var discounted = com.vidya.master.workflow.dto.PlanSelectionRequest.builder().planId(plan).isTrial(false).autoRenew(true)
                .discountAmount(new BigDecimal("100.00")).discountReason("Field promise").build();

        for (PlatformUser u : List.of(agent, communityAdmin)) {
            assertThatThrownBy(() -> as(u, () -> onboarding.selectPlan(onb, discounted))).as(u.getEmail())
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        }
        assertThat(rows(school)).isEmpty();

        // normal selection without a discount still works for the field agent
        as(agent, () -> onboarding.selectPlan(onb, selection(plan)));
        UUID first = jdbc.queryForObject("SELECT id FROM school_subscription WHERE school_id = ?", UUID.class, school);
        assertThat(row(first).get("discount_amount")).isEqualTo(new BigDecimal("0.00"));
        assertThat(row(first).get("final_amount")).isEqualTo(new BigDecimal("1180.00"));

        // a platform discount needs a reason; with one it is applied and audited with the actor, amount and reason
        write("UPDATE school_onboarding SET status = 'PAYMENT_PENDING' WHERE id = ?", onb);
        var noReason = com.vidya.master.workflow.dto.PlanSelectionRequest.builder().planId(plan).isTrial(false).autoRenew(true)
                .discountAmount(new BigDecimal("100.00")).build();
        assertThatThrownBy(() -> as(admin, () -> onboarding.selectPlan(onb, noReason))).isInstanceOf(BusinessException.class)
                .hasMessageContaining("reason");
        assertThat(statusOf(first)).isEqualTo("ACTIVE");
        as(admin, () -> onboarding.selectPlan(onb, discounted));
        UUID second = jdbc.queryForObject("SELECT id FROM school_subscription WHERE school_id = ? AND status = 'ACTIVE'", UUID.class, school);
        assertThat(row(second).get("discount_amount")).isEqualTo(new BigDecimal("100.00"));
        assertThat(row(second).get("final_amount")).isEqualTo(new BigDecimal("1062.00"));
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'SCHOOL_SUBSCRIPTION' AND entity_id = '" + second
                + "' AND action = 'CREATE' AND performed_by = '" + admin.getId() + "' AND (new_value->>'discountAmount')::numeric = 100"
                + " AND new_value->>'discountReason' = 'Field promise'")).isEqualTo(1);
        // the onboarding history records the same actor, amount and reason
        assertThat(count("SELECT COUNT(*) FROM onboarding_activity WHERE onboarding_id = '" + onb + "' AND action = 'PLAN_SELECTED'"
                + " AND performed_by = '" + admin.getId() + "' AND (metadata->>'discountAmount')::numeric = 100"
                + " AND metadata->>'discount' = 'INR 100.00' AND metadata->>'discountReason' = 'Field promise'")).isEqualTo(1);
        // the field agent's earlier selection has no discount and so no reason
        assertThat(count("SELECT COUNT(*) FROM onboarding_activity WHERE onboarding_id = '" + onb + "' AND action = 'PLAN_SELECTED'"
                + " AND performed_by = '" + agent.getId() + "' AND (metadata->>'discountAmount')::numeric = 0"
                + " AND NOT (metadata ? 'discountReason') AND NOT (metadata ? 'discount')")).isEqualTo(1);
        // ... and the onboarding page's history shows the amount and the reason
        String history;
        try {
            history = page(webLogin(admin), "/app/onboarding/" + onbCode + "?tab=activity");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        assertThat(history).contains("Discount reason").contains("Field promise").contains("INR 100.00");
        assertThat(currentCount(school)).isEqualTo(1);
    }

    @Test
    @DisplayName("Suspension: no features through the plan or overrides (tree, feature, module, enabled codes); the kill switch holds; reactivation restores them without new dates")
    void suspensionAndOverrides() {
        UUID attendance = jdbc.queryForObject("SELECT id FROM subscription_feature WHERE feature_code = 'ATTENDANCE'", UUID.class);
        UUID plan = as(admin, () -> plans.createPlan(code(), new PlanTerms("Plan with attendance", "Test plan", BillingCycle.MONTHLY,
                new BigDecimal("1000.00"), "INR", 0, PlanTier.PRO, LocalDate.now(),
                List.of(new com.vidya.master.subscription.management.PlanManagementViews.EntitlementCommand(attendance, null)))));
        as(admin, () -> plans.publish(plan, version(plan), false));
        UUID school = school("SUSP");
        UUID s = as(admin, () -> subs.create(school, cmd(plan)));
        as(admin, () -> { subs.saveOverride(s, "FEES", true, null, "Pilot"); return null; });
        Object end = row(s).get("end_date");

        assertGranted(school, true);

        as(admin, () -> { subs.suspend(s, subVersion(s), "Unpaid"); return null; });
        assertGranted(school, false);
        var detail = as(admin, () -> subs.subscription(s)).orElseThrow();
        assertThat(detail.entitlements()).allSatisfy(g -> assertThat(g.items()).allSatisfy(l -> assertThat(l.enabled()).isFalse()));
        // the override itself is kept, only its effect is withheld
        assertThat(count("SELECT COUNT(*) FROM school_subscription_feature_override WHERE school_id = '" + school + "'")).isEqualTo(1);

        as(admin, () -> { subs.reactivate(s, subVersion(s), null); return null; });
        assertGranted(school, true);
        assertThat(row(s).get("end_date")).isEqualTo(end);

        // kill switch: an INACTIVE catalogue feature stays off although the override enables it
        write("UPDATE subscription_feature SET status = 'INACTIVE' WHERE feature_code = 'FEES'");
        try {
            assertThat(entitlementService.isFeatureEnabled(school, "FEES")).isFalse();
            assertThat(entitlementService.getEnabledFeatureCodes(school)).doesNotContain("FEES").contains("ATTENDANCE");
            assertThat(entitlementService.isModuleEnabled(school, "FEES")).isFalse();
        } finally {
            write("UPDATE subscription_feature SET status = 'ACTIVE' WHERE feature_code = 'FEES'");
        }
    }

    @Test
    @DisplayName("Suspension reaches cached permissions at once: a school user's effective access loses the plan and override features on suspend and regains them on reactivate, without waiting for the cache TTL")
    void suspensionEvictsCachedAccess() {
        UUID attendance = jdbc.queryForObject("SELECT id FROM subscription_feature WHERE feature_code = 'ATTENDANCE'", UUID.class);
        UUID plan = as(admin, () -> plans.createPlan(code(), new PlanTerms("Plan with attendance", "Test plan", BillingCycle.MONTHLY,
                new BigDecimal("1000.00"), "INR", 0, PlanTier.PRO, LocalDate.now(),
                List.of(new com.vidya.master.subscription.management.PlanManagementViews.EntitlementCommand(attendance, null)))));
        as(admin, () -> plans.publish(plan, version(plan), false));
        UUID school = school("CACHE");
        UUID s = as(admin, () -> subs.create(school, cmd(plan)));
        as(admin, () -> { subs.saveOverride(s, "FEES", true, null, "Pilot"); return null; });
        String id = shortId();
        PlatformUser owner = userRepository.save(new PlatformUser("USR-SM-" + id.toUpperCase(), "owner-" + id + "@subs.test",
                passwordHash, "Test", "Owner", "+919800000000", PlatformRole.SCHOOL_OWNER, school));

        // warm the cache (default TTL 60 s), then change the subscription without evicting it by hand
        assertThat(effectiveAccessService.getAccess(owner).enabledFeatures()).contains("ATTENDANCE", "FEES");
        as(admin, () -> { subs.suspend(s, subVersion(s), "Unpaid"); return null; });
        assertThat(effectiveAccessService.getAccess(owner).enabledFeatures()).as("after suspend").isEmpty();
        as(admin, () -> { subs.reactivate(s, subVersion(s), null); return null; });
        assertThat(effectiveAccessService.getAccess(owner).enabledFeatures()).as("after reactivate").contains("ATTENDANCE", "FEES");
        as(admin, () -> { subs.cancel(s, subVersion(s), "Closed"); return null; });
        assertThat(effectiveAccessService.getAccess(owner).enabledFeatures()).as("after cancel").isEmpty();
    }

    private void assertGranted(UUID school, boolean granted) {
        assertThat(entitlementService.isFeatureEnabled(school, "ATTENDANCE")).as("plan feature").isEqualTo(granted);
        assertThat(entitlementService.isFeatureEnabled(school, "FEES")).as("override feature").isEqualTo(granted);
        assertThat(entitlementService.isModuleEnabled(school, "ATTENDANCE")).isEqualTo(granted);
        assertThat(entitlementService.isModuleEnabled(school, "FEES")).isEqualTo(granted);
        if (granted) {
            assertThat(entitlementService.getEnabledFeatureCodes(school)).contains("ATTENDANCE", "FEES");
        } else {
            assertThat(entitlementService.getEnabledFeatureCodes(school)).isEmpty();
        }
        var tree = entitlementService.getSchoolEntitlements(school);
        java.util.Set<String> enabled = new java.util.HashSet<>();
        tree.modules().forEach(m -> m.subFeatures().forEach(f -> {
            if (f.isEnabled()) {
                enabled.add(f.featureCode());
            }
        }));
        if (granted) {
            assertThat(enabled).contains("ATTENDANCE", "FEES");
        } else {
            assertThat(enabled).isEmpty();
        }
    }

    @Test
    @DisplayName("TRIAL renewal: allowed inside the renewal window into a new ACTIVE period; outside it refused with an explicit message")
    void trialRenewal() throws Exception {
        UUID plan = activePlan("1000.00");
        UUID school = school("TR");
        UUID trial = legacy(school, plan, "TRIAL", 10);
        Map<String, Object> before = row(trial);
        UUID renewed = as(admin, () -> subs.renew(trial, subVersion(trial), null, null));
        assertThat(statusOf(trial)).isEqualTo("EXPIRED");
        Map<String, Object> next = row(renewed);
        assertThat(next.get("status")).isEqualTo("ACTIVE");
        assertThat(next.get("start_date").toString()).isEqualTo(before.get("end_date").toString());
        assertThat(next.get("trial_end_date")).isNull();
        assertThat(next.get("final_amount")).isEqualTo(new BigDecimal("1180.00"));
        assertThat(currentCount(school)).isEqualTo(1);

        UUID school2 = school("TR");
        UUID far = legacy(school2, plan, "TRIAL", 60);
        Map<String, Object> farBefore = row(far);
        assertThatThrownBy(() -> as(admin, () -> subs.renew(far, subVersion(far), null, null)))
                .isInstanceOf(BusinessException.class)
                .isNotInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("is a trial")
                .hasMessageContaining(LocalDate.now().plusDays(30).toString());
        assertThat(row(far)).isEqualTo(farBefore);
        assertThat(rows(school2)).hasSize(1);
        assertThat(page(webLogin(admin), "/app/subscriptions/" + far)).contains("is a trial");
    }

    private long detailStatements(Statistics stats, MockHttpSession web, UUID id) throws Exception {
        stats.clear();
        page(web, "/app/subscriptions/" + id);
        return stats.getPrepareStatementCount();
    }

    private UUID activePlan(String price) {
        UUID id = as(admin, () -> plans.createPlan(code(), terms(price, BillingCycle.MONTHLY, 0)));
        as(admin, () -> plans.publish(id, version(id), false));
        return id;
    }

    private static PlanTerms terms(String price, BillingCycle cycle, int trialDays) {
        return new PlanTerms("Plan " + price, "Test plan", cycle, new BigDecimal(price), "INR", trialDays, PlanTier.PRO,
                LocalDate.now(), List.of());
    }

    private static SubscribeCommand cmd(UUID planId) {
        return new SubscribeCommand(planId, false, true, null, null);
    }

    private static com.vidya.master.workflow.dto.PlanSelectionRequest selection(UUID planId) {
        return com.vidya.master.workflow.dto.PlanSelectionRequest.builder().planId(planId).isTrial(false).autoRenew(true).build();
    }

    private String code() {
        return "SM_" + shortId().toUpperCase();
    }

    private long version(UUID planId) {
        Long v = jdbc.queryForObject("SELECT version_lock FROM subscription_plan WHERE id = ?", Long.class, planId);
        return v == null ? 0 : v;
    }

    private String planCode(UUID planId) {
        return jdbc.queryForObject("SELECT plan_code FROM subscription_plan WHERE id = ?", String.class, planId);
    }

    /** A subscription row as older code could write it (any plan status, no checks), inserted directly. */
    private UUID legacy(UUID schoolId, UUID planId, String status, int endInDays) {
        UUID id = UUID.randomUUID();
        write("INSERT INTO school_subscription (id, subscription_code, school_id, plan_id, plan_code, plan_version, start_date, "
                        + "end_date, billing_cycle, base_amount, discount_amount, tax_amount, final_amount, currency, status, auto_renew, trial_end_date) "
                        + "SELECT ?, ?, ?, id, plan_code, version, CURRENT_DATE - 20, CURRENT_DATE + ?, billing_cycle, base_price, 0, 0, "
                        + "base_price, currency, ?, false, CASE WHEN ? = 'TRIAL' THEN CURRENT_DATE + 1 END FROM subscription_plan WHERE id = ?",
                id, "SUB-LEG-" + shortId().toUpperCase(), schoolId, endInDays, status, status, planId);
        return id;
    }

    private Map<String, Object> row(UUID subscriptionId) {
        return jdbc.queryForMap("SELECT * FROM school_subscription WHERE id = ?", subscriptionId);
    }

    private List<Map<String, Object>> rows(UUID schoolId) {
        return jdbc.queryForList("SELECT * FROM school_subscription WHERE school_id = ? ORDER BY subscription_code", schoolId);
    }

    private String statusOf(UUID subscriptionId) {
        return jdbc.queryForObject("SELECT status FROM school_subscription WHERE id = ?", String.class, subscriptionId);
    }

    private long subVersion(UUID subscriptionId) {
        Long v = jdbc.queryForObject("SELECT version FROM school_subscription WHERE id = ?", Long.class, subscriptionId);
        return v == null ? 0 : v;
    }

    private long currentCount(UUID schoolId) {
        return count("SELECT COUNT(*) FROM school_subscription WHERE school_id = '" + schoolId
                + "' AND status IN ('TRIAL','ACTIVE','PAYMENT_PENDING','PAST_DUE','SUSPENDED')");
    }

    private List<String> actions(String entityType, UUID entityId) {
        return jdbc.queryForList("SELECT action FROM audit_log WHERE entity_type = ? AND entity_id = ?", String.class, entityType, entityId);
    }

    private String schoolCode(UUID schoolId) {
        return jdbc.queryForObject("SELECT school_code FROM school WHERE id = ?", String.class, schoolId);
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder r, String body) {
        return r.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private String page(MockHttpSession web, String path) throws Exception {
        MvcResult r = mvc.perform(get(path).session(web)).andReturn();
        assertThat(r.getResponse().getStatus()).as(path).isEqualTo(200);
        return r.getResponse().getContentAsString();
    }

    private int status(MockHttpServletRequestBuilder request, String bearer) throws Exception {
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    private <T> T as(PlatformUser user, Supplier<T> call) {
        var principal = userDetailsService.loadPrincipal(user.getEmail(), null);
        var ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(ctx);
        try {
            return call.get();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private PlatformUser user(PlatformRole role) {
        String id = shortId();
        UUID schoolId = role.getScope().isSchoolBound() ? school("USR") : null;
        PlatformUser user = new PlatformUser("USR-SM-" + id.toUpperCase(), role.name().toLowerCase() + "-" + id + "@subs.test",
                passwordHash, "Test", role.name(), "+919800000000", role, schoolId);
        return userRepository.save(user);
    }

    private UUID school(String tag) {
        UUID id = UUID.randomUUID();
        String code = "SMS" + id.toString().substring(0, 8).toUpperCase();
        write("INSERT INTO school (id, school_code, school_name, email, status) VALUES (?, ?, ?, ?, 'ACTIVE')",
                id, code, "Subscription School " + tag + " " + code, code.toLowerCase() + "@school.test");
        return id;
    }

    private void override(PlatformUser user, String permissionCode, String effect) {
        write("INSERT INTO user_permission_override (user_id, permission_id, effect, reason) "
                + "SELECT ?, id, ?, 'Step 3.8 test' FROM access_permission WHERE permission_code = ?", user.getId(), effect, permissionCode);
        effectiveAccessService.evict(user.getId());
    }

    private String token(PlatformUser user) {
        UUID sessionId = sessionService.open(user, null, Instant.now().plus(Duration.ofHours(1))).getId();
        return jwtTokenProvider.generateAccessToken(user.getId(), user.getEmail(), user.getUserCode(),
                user.getPlatformRole().name(), user.getSchoolId(), null, sessionId);
    }

    private MockHttpSession webLogin(PlatformUser user) throws Exception {
        MvcResult r = mvc.perform(post("/login").with(csrf()).param("email", user.getEmail()).param("password", PASSWORD)).andReturn();
        assertThat(r.getResponse().getRedirectedUrl()).as("login of " + user.getEmail()).isEqualTo("/app");
        return (MockHttpSession) r.getRequest().getSession(false);
    }

    private void write(String sql, Object... args) {
        tx.executeWithoutResult(s -> jdbc.update(sql, args));
    }

    private long count(String sql) {
        Long n = jdbc.queryForObject(sql, Long.class);
        return n == null ? 0 : n;
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
