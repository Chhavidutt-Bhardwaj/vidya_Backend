package com.vidya.integration.onboarding;

import com.jayway.jsonpath.JsonPath;
import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.onboarding.entity.SchoolOnboarding;
import com.vidya.master.onboarding.management.OnboardingManagementService;
import com.vidya.master.onboarding.management.OnboardingViews;
import com.vidya.master.onboarding.repository.SchoolOnboardingRepository;
import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.security.access.service.EffectiveAccessService;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.jwt.JwtTokenProvider;
import com.vidya.security.repository.PlatformUserRepository;
import com.vidya.security.service.PlatformUserDetailsService;
import com.vidya.security.session.service.SessionService;
import com.vidya.tenant.datasource.CredentialResolver;
import com.vidya.tenant.registry.TenantRegistryService;
import com.vidya.web.app.onboarding.OnboardingWebController;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Step 3.4: Platform Onboarding Management end to end against PostgreSQL and Redis containers. Real form
 * sign-in + CSRF, database-resolved permissions and overrides, method security, the real workflow, real
 * tenant provisioning (database creation, Flyway, initialization) inside the container, and the tenant
 * registry with its Redis cache. Only the secret store is replaced, so a provisioning outage can be simulated.
 * Every record is created by the test itself in throw-away containers.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@Testcontainers
class OnboardingManagementPostgresIntegrationTest {

    private static final String PASSWORD = "Password@123";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("vidya_master").withUsername("postgres").withPassword("postgres");

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static final OnboardingSecurityIntegrationTest.FlakyCredentialResolver CREDENTIALS =
            new OnboardingSecurityIntegrationTest.FlakyCredentialResolver(Map.of(
                    "TENANT_DB_USER", "vidya_tenant_app", "TENANT_DB_PASS", "tenant_app_pw"));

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
        r.add("vidya.security.jwt.secret", () -> "step-3-4-onboarding-management-test-secret-at-least-256-bits!");
    }

    @TestConfiguration
    static class TestCredentialsConfig {
        @Bean
        @Primary
        CredentialResolver testCredentialResolver() {
            return CREDENTIALS;
        }
    }

    @Autowired private WebApplicationContext context;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private SessionService sessionService;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private PlatformUserRepository userRepository;
    @Autowired private EffectiveAccessService effectiveAccessService;
    @Autowired private PlatformUserDetailsService userDetailsService;
    @Autowired private TenantRegistryService tenantRegistryService;
    @Autowired private SchoolOnboardingRepository onboardingRepository;
    @Autowired private OnboardingManagementService managementService;
    @Autowired @Qualifier("masterDataSource") private DataSource masterDataSource;
    @Autowired @Qualifier("masterEntityManagerFactory") private EntityManagerFactory masterEmf;
    @Autowired @Qualifier("masterTransactionManager") private PlatformTransactionManager masterTx;

    private MockMvc mvc;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private String passwordHash;
    private PlatformUser admin;
    private String adminToken;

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
        CREDENTIALS.failuresRemaining.set(0);
        admin = user(PlatformRole.PLATFORM_ADMIN, null);
        adminToken = token(admin);
    }

    // ================================================================== full lifecycle

    @Test
    @DisplayName("Full lifecycle through the web pages: verify, plan, offline payment, approve, real provisioning, "
            + "administrator, activation; every step audited under the signed-in user; replays refused")
    void fullLifecycleThroughWeb() throws Exception {
        UUID id = submitted("Lifecycle");
        String code = codeOf(id);
        UUID schoolId = schoolIdOf(id);
        MockHttpSession web = webLogin(admin);
        String forged = UUID.randomUUID().toString();

        // Review.
        assertThat(flash(webPost(web, code, "/verify").param("notes", "Documents checked").param("performedBy", forged)))
                .containsKey("flashSuccess");
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.VERIFIED);
        assertThat(flash(webPost(web, code, "/verify"))).containsKey("flashError"); // replay
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.VERIFIED);

        // Plan (only an offered plan) and offline payment request.
        UUID planId = plan(id, true);
        assertThat(flash(webPost(web, code, "/plan").param("planId", UUID.randomUUID().toString()))).containsKey("flashError");
        assertThat(flash(webPost(web, code, "/plan").param("planId", planId.toString()))).containsKey("flashSuccess");
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.PLAN_SELECTED);
        assertThat(flash(webPost(web, code, "/payment/request").param("method", "NEFT"))).containsKey("flashSuccess");
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.PAYMENT_PENDING);
        assertThat(count("SELECT COUNT(*) FROM payment_transaction WHERE onboarding_id = '" + id
                + "' AND payment_provider = 'MANUAL' AND status <> 'SUCCESS'")).isEqualTo(1);

        // A request without a reference is refused; then confirmation with reference; replay refused.
        assertThat(flash(webPost(web, code, "/payment/confirm").param("method", "NEFT"))).containsKey("flashError");
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.PAYMENT_PENDING);
        assertThat(flash(webPost(web, code, "/payment/confirm").param("method", "NEFT").param("reference", "UTR-0001")))
                .containsKey("flashSuccess");
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.PAYMENT_COMPLETED);
        assertThat(flash(webPost(web, code, "/payment/confirm").param("method", "NEFT").param("reference", "UTR-0002")))
                .containsKey("flashError");
        assertThat(count("SELECT COUNT(*) FROM payment_transaction WHERE onboarding_id = '" + id + "' AND status = 'SUCCESS'"))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM onboarding_activity WHERE onboarding_id = '" + id
                + "' AND action = 'PAYMENT_COMPLETED'")).isEqualTo(1);

        // Approve; activation is not offered before provisioning.
        assertThat(flash(webPost(web, code, "/activate"))).containsKey("flashError");
        assertThat(flash(webPost(web, code, "/approve"))).containsKey("flashSuccess");
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.APPROVED);

        // Real provisioning inside the PostgreSQL container.
        assertThat(flash(webPost(web, code, "/provision"))).containsKey("flashSuccess");
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.PROVISIONED);
        String tenantCode = value("SELECT tenant_code FROM tenant WHERE school_id = ?", schoolId);
        String database = value("SELECT database_name FROM tenant WHERE school_id = ?", schoolId);
        assertThat(count("SELECT COUNT(*) FROM pg_database WHERE datname = '" + database + "'")).isEqualTo(1);
        assertThat(value("SELECT status FROM school WHERE id = ?", schoolId)).isNotEqualTo("ACTIVE");
        assertThat(flash(webPost(web, code, "/provision"))).containsKey("flashError"); // no second run
        assertThat(count("SELECT COUNT(*) FROM tenant WHERE school_id = '" + schoolId + "'")).isEqualTo(1);

        // Warm the registry cache with the pre-activation state.
        assertThat(tenantRegistryService.findByTenantCode(tenantCode)).get().extracting(r -> r.status()).isNotEqualTo("ACTIVE");

        // Activation is refused until an administrator exists; then the administrator is created once.
        assertThat(flash(webPost(web, code, "/activate"))).containsKey("flashError");
        String adminEmail = "owner-" + shortId() + "@lifecycle.test";
        Map<String, Object> created = flash(webPost(web, code, "/admin").param("firstName", "Asha").param("lastName", "Rao")
                .param("email", adminEmail).param("password", "chosen-by-browser"));
        assertThat(created).containsKey("flashSuccess").containsKey("adminCredentials");
        OnboardingWebController.AdminCredentials credentials = (OnboardingWebController.AdminCredentials) created.get("adminCredentials");
        assertThat(credentials.email()).isEqualTo(adminEmail);
        assertThat(credentials.temporaryPassword()).isNotBlank().isNotEqualTo("chosen-by-browser");
        assertThat(flash(webPost(web, code, "/admin").param("firstName", "Eve").param("email", "eve-" + shortId() + "@x.test")))
                .containsKey("flashError"); // only one initial administrator

        // Activation: school and tenant ACTIVE together; the cached registry entry was evicted after commit.
        assertThat(flash(webPost(web, code, "/activate").param("notes", "Go live"))).containsKey("flashSuccess");
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.ACTIVE);
        assertThat(value("SELECT status FROM school WHERE id = ?", schoolId)).isEqualTo("ACTIVE");
        assertThat(value("SELECT status FROM tenant WHERE school_id = ?", schoolId)).isEqualTo("ACTIVE");
        assertThat(tenantRegistryService.findByTenantCode(tenantCode)).get().extracting(r -> r.status()).isEqualTo("ACTIVE");
        assertThat(flash(webPost(web, code, "/activate"))).containsKey("flashError"); // replay

        // Audit: every platform action is attributed to the signed-in admin, never a forged id; no secrets.
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT action, CAST(performed_by AS varchar) AS actor, "
                + "CAST(metadata AS varchar) AS meta FROM onboarding_activity WHERE onboarding_id = ? "
                + "AND performed_by_type = 'PLATFORM_USER'", id);
        assertThat(rows).extracting(r -> r.get("action")).contains("ONBOARDING_VERIFIED", "PLAN_SELECTED",
                "ONBOARDING_APPROVED", "TENANT_PROVISIONING_COMPLETED", "ADMIN_CREATED", "SCHOOL_ACTIVATED");
        for (Map<String, Object> row : rows) {
            assertThat(row.get("actor")).as(String.valueOf(row.get("action"))).isEqualTo(admin.getId().toString());
            assertThat(String.valueOf(row.get("meta"))).doesNotContain(credentials.temporaryPassword()).doesNotContain(forged);
        }

        // The detail page now shows the finished application; the password is not on it.
        String page = mvc.perform(get("/app/onboarding/" + code).param("tab", "provisioning").session(web))
                .andReturn().getResponse().getContentAsString();
        assertThat(page).contains(adminEmail, tenantCode).doesNotContain(credentials.temporaryPassword());
    }

    // ================================================================== provisioning failure and retry

    @Test
    @DisplayName("Provisioning failure leaves the school inactive and is retryable; the retry resumes and succeeds")
    void provisioningFailureAndRetry() throws Exception {
        UUID id = approved("Failing");
        String code = codeOf(id);
        UUID schoolId = schoolIdOf(id);
        MockHttpSession web = webLogin(admin);

        CREDENTIALS.failuresRemaining.set(1); // secret store outage at the database step
        Map<String, Object> failed = flash(webPost(web, code, "/provision"));
        assertThat(failed).containsKey("flashError").doesNotContainKey("flashSuccess");
        assertThat(String.valueOf(failed.get("flashError"))).doesNotContain("Simulated secret-store outage");
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.PROVISIONING_FAILED);
        assertThat(value("SELECT status FROM school WHERE id = ?", schoolId)).isNotEqualTo("ACTIVE");
        assertThat(value("SELECT status FROM tenant WHERE school_id = ?", schoolId)).isNotEqualTo("ACTIVE");
        assertThat(count("SELECT COUNT(*) FROM onboarding_activity WHERE onboarding_id = '" + id
                + "' AND action = 'TENANT_PROVISIONING_FAILED'")).isEqualTo(1);

        String page = mvc.perform(get("/app/onboarding/" + code).session(web)).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("data-field=\"provisioning-failed\"", "data-action=\"RETRY_PROVISIONING\"")
                .doesNotContain("Simulated secret-store outage");

        assertThat(flash(webPost(web, code, "/provision"))).containsKey("flashSuccess");
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.PROVISIONED);
        assertThat(count("SELECT COUNT(*) FROM tenant WHERE school_id = '" + schoolId + "'")).isEqualTo(1);
        assertThat(value("SELECT status FROM school WHERE id = ?", schoolId)).isNotEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("A provisioning attempt still marked as running is not started a second time")
    void runningProvisioningNotDuplicated() throws Exception {
        UUID id = approved("Running");
        String code = codeOf(id);
        // Simulate another node that has just moved the application to PROVISIONING and is still working.
        tx.executeWithoutResult(s -> jdbc.update(
                "UPDATE school_onboarding SET status = 'PROVISIONING', updated_at = NOW() WHERE id = ?", id));
        MockHttpSession web = webLogin(admin);
        assertThat(flash(webPost(web, code, "/provision"))).containsKey("flashError");
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.PROVISIONING);
        assertThat(count("SELECT COUNT(*) FROM tenant WHERE school_id = '" + schoolIdOf(id) + "'")).isZero();
        assertThat(status(post("/api/v1/onboarding/" + id + "/provision"), adminToken)).isEqualTo(422);
    }

    // ================================================================== duplicates and concurrency

    @Test
    @DisplayName("Concurrent offline-payment confirmations: exactly one succeeds, one completion is recorded")
    void concurrentPaymentConfirmation() throws Exception {
        UUID id = paymentPending("Concurrent");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                String reference = "UTR-C" + i;
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        as(admin, () -> managementService.confirmManualPayment(id, PaymentMethod.NEFT, reference, null));
                        ok.incrementAndGet();
                    } catch (RuntimeException expected) {
                        // refused: already confirmed / optimistic lock / wrong status
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(ok.get()).isGreaterThanOrEqualTo(1);
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.PAYMENT_COMPLETED);
        assertThat(count("SELECT COUNT(*) FROM payment_transaction WHERE onboarding_id = '" + id + "' AND status = 'SUCCESS'"))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM onboarding_activity WHERE onboarding_id = '" + id
                + "' AND action = 'PAYMENT_COMPLETED'")).isEqualTo(1);
    }

    @Test
    @DisplayName("API replays are refused: repeated information request, manual confirm of a closed payment")
    void apiReplaysRefused() throws Exception {
        UUID id = submitted("Replay");
        String body = "{\"verified\":false,\"notes\":\"Send the NOC\"}";
        assertThat(status(post("/api/v1/onboarding/" + id + "/verify").contentType(MediaType.APPLICATION_JSON).content(body),
                adminToken)).isEqualTo(200);
        assertThat(status(post("/api/v1/onboarding/" + id + "/verify").contentType(MediaType.APPLICATION_JSON).content(body),
                adminToken)).isEqualTo(422);
        assertThat(count("SELECT COUNT(*) FROM onboarding_activity WHERE onboarding_id = '" + id
                + "' AND new_status = 'VERIFICATION_PENDING'")).isEqualTo(1);

        UUID pending = paymentPending("Closed");
        UUID txId = UUID.fromString(value("SELECT CAST(id AS varchar) FROM payment_transaction WHERE onboarding_id = ? "
                + "AND payment_provider = 'MANUAL'", pending));
        tx.executeWithoutResult(s -> jdbc.update("UPDATE payment_transaction SET status = 'CANCELLED' WHERE id = ?", txId));
        assertThatStatus(() -> as(admin, () -> managementService.confirmManualPayment(pending, PaymentMethod.NEFT, "UTR-X", null)));
        assertThat(value("SELECT status FROM payment_transaction WHERE id = ?", txId)).isEqualTo("CANCELLED");
        assertThat(statusOf(pending)).isEqualTo(OnboardingStatus.PAYMENT_PENDING);
    }

    @Test
    @DisplayName("A free plan has nothing to collect: no payment is offered or created, the waiver path remains")
    void freePlanHasNoPayment() throws Exception {
        UUID id = submitted("Free");
        expectOk(post("/api/v1/onboarding/" + id + "/verify").contentType(MediaType.APPLICATION_JSON)
                .content("{\"verified\":true,\"notes\":\"ok\"}"));
        String code = codeOf(id);
        MockHttpSession web = webLogin(admin);
        assertThat(flash(webPost(web, code, "/plan").param("planId", plan(id, false).toString()))).containsKey("flashSuccess");
        String page = mvc.perform(get("/app/onboarding/" + code).session(web)).andReturn().getResponse().getContentAsString();
        assertThat(page).doesNotContain("data-action=\"REQUEST_MANUAL_PAYMENT\"").contains("data-action=\"WAIVE_PAYMENT\"");
        Map<String, Object> refused = flash(webPost(web, code, "/payment/request").param("method", "NEFT"));
        assertThat(refused).containsKey("flashError");
        assertThat(count("SELECT COUNT(*) FROM payment_transaction WHERE onboarding_id = '" + id + "'")).isZero();
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.PLAN_SELECTED);
        assertThat(flash(webPost(web, code, "/payment/waive").param("reason", "Free community plan"))).containsKey("flashSuccess");
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.PAYMENT_WAIVED);
    }

    // ================================================================== authorization

    @Test
    @DisplayName("School owners and principals cannot open the module; other schools' codes are refused by the API too")
    void schoolUsersDenied() throws Exception {
        UUID mine = submitted("Mine");
        UUID other = submitted("Other");
        PlatformUser owner = user(PlatformRole.SCHOOL_OWNER, schoolIdOf(mine));
        PlatformUser principal = user(PlatformRole.PRINCIPAL, schoolIdOf(mine));
        for (PlatformUser u : List.of(owner, principal)) {
            MockHttpSession web = webLogin(u);
            assertThat(mvc.perform(get("/app/onboarding").session(web)).andReturn().getResponse().getStatus()).isEqualTo(403);
            assertThat(mvc.perform(get("/app/onboarding/" + codeOf(mine)).session(web)).andReturn().getResponse().getStatus())
                    .isEqualTo(403);
            assertThat(mvc.perform(post("/app/onboarding/" + codeOf(mine) + "/verify").with(csrf()).session(web))
                    .andReturn().getResponse().getStatus()).isEqualTo(403);
        }
        String ownerToken = token(owner);
        assertThat(status(get("/api/v1/onboarding/code/" + codeOf(mine)), ownerToken)).isEqualTo(200);
        assertThat(status(get("/api/v1/onboarding/code/" + codeOf(other)), ownerToken)).isEqualTo(403);
        assertThat(statusOf(mine)).isEqualTo(OnboardingStatus.SUBMITTED);
    }

    @Test
    @DisplayName("Database overrides apply: DENY removes an action, GRANT gives read access but no actions")
    void permissionOverrides() throws Exception {
        UUID id = submitted("Overrides");
        String code = codeOf(id);

        PlatformUser denied = user(PlatformRole.PLATFORM_ADMIN, null);
        override(denied, "ONBOARDING_VERIFY", "DENY");
        MockHttpSession deniedWeb = webLogin(denied);
        String page = mvc.perform(get("/app/onboarding/" + code).session(deniedWeb)).andReturn().getResponse().getContentAsString();
        assertThat(page).doesNotContain("data-action=\"VERIFY\"").contains("data-action=\"REJECT\"");
        assertThat(mvc.perform(webPost(deniedWeb, code, "/verify")).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.SUBMITTED);

        PlatformUser staff = user(PlatformRole.PLATFORM_STAFF, null);
        MockHttpSession staffWeb = webLogin(staff);
        assertThat(mvc.perform(get("/app/onboarding").session(staffWeb)).andReturn().getResponse().getStatus()).isEqualTo(403);
        override(staff, "ONBOARDING_READ", "GRANT");
        assertThat(mvc.perform(get("/app/onboarding").session(staffWeb)).andReturn().getResponse().getStatus()).isEqualTo(200);
        String staffPage = mvc.perform(get("/app/onboarding/" + code).session(staffWeb)).andReturn().getResponse().getContentAsString();
        assertThat(staffPage).doesNotContain("data-action=\"");
        assertThat(mvc.perform(webPost(staffWeb, code, "/reject").param("reason", "x")).andReturn().getResponse().getStatus())
                .isEqualTo(403);
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.SUBMITTED);
    }

    // ================================================================== list, overview and performance

    @Test
    @DisplayName("Overview counts come from the database; search, status filter and paging run in SQL")
    void overviewAndSearch() throws Exception {
        UUID a = submitted("Searchable");
        UUID b = paymentPending("Payer");
        OnboardingViews.Overview overview = as(admin, () -> managementService.overview(5));
        assertThat(overview.total()).isEqualTo(count("SELECT COUNT(*) FROM school_onboarding"));
        assertThat(overview.byStatus().getOrDefault(OnboardingStatus.SUBMITTED, 0L))
                .isEqualTo(count("SELECT COUNT(*) FROM school_onboarding WHERE status = 'SUBMITTED'"));
        assertThat(overview.byStage().values().stream().mapToLong(Long::longValue).sum()).isEqualTo(overview.total());

        var byCode = as(admin, () -> managementService.search(new OnboardingViews.SearchCriteria(codeOf(a).toLowerCase(),
                EnumSet.allOf(OnboardingStatus.class), null, null, null, OnboardingViews.PaymentFilter.ANY), PageRequest.of(0, 10)));
        assertThat(byCode.getContent()).extracting(OnboardingViews.ListRow::onboardingCode).containsExactly(codeOf(a));

        var pendingOnly = as(admin, () -> managementService.search(new OnboardingViews.SearchCriteria(null,
                EnumSet.of(OnboardingStatus.PAYMENT_PENDING), null, null, null, OnboardingViews.PaymentFilter.ANY), PageRequest.of(0, 50)));
        assertThat(pendingOnly.getContent()).extracting(OnboardingViews.ListRow::onboardingCode).contains(codeOf(b))
                .doesNotContain(codeOf(a));
        assertThat(pendingOnly.getContent()).allSatisfy(r -> assertThat(r.status()).isEqualTo(OnboardingStatus.PAYMENT_PENDING));

        MockHttpSession web = webLogin(admin);
        String html = mvc.perform(get("/app/onboarding").param("q", codeOf(b)).session(web)).andReturn().getResponse().getContentAsString();
        assertThat(html).contains(codeOf(b)).contains("data-kpi=\"total\"").doesNotContain(b.toString());
    }

    @Test
    @DisplayName("The list runs the same number of SQL statements for 10 or 50 rows (no N+1)")
    void listStatementCountIsConstant() throws Exception {
        MockHttpSession web = webLogin(admin);
        for (int i = 0; i < 11; i++) {
            submitted("Bulk A" + i);
        }
        Statistics stats = masterEmf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            long small = statementsForList(stats, web, 10);
            for (int i = 0; i < 40; i++) {
                submitted("Bulk B" + i);
            }
            long large = statementsForList(stats, web, 50);
            assertThat(large).as("statements for 50 rows vs 10 rows").isEqualTo(small);
        } finally {
            stats.setStatisticsEnabled(false);
        }
    }

    // ================================================================== fixtures

    private long statementsForList(Statistics stats, MockHttpSession web, int size) throws Exception {
        stats.clear();
        MvcResult r = mvc.perform(get("/app/onboarding").param("size", String.valueOf(size)).session(web)).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(r.getResponse().getContentAsString().split("data-application=\"", -1).length - 1).isEqualTo(size);
        return stats.getPrepareStatementCount();
    }

    private UUID submitted(String name) throws Exception {
        String body = "{\"source\":\"DIRECT\",\"schoolName\":\"" + name + " School " + shortId() + "\","
                + "\"email\":\"school-" + shortId() + "@example.org\",\"phone\":\"9876543210\","
                + "\"city\":\"Pune\",\"state\":\"MH\",\"primaryBoard\":\"STATE\",\"contactPersonName\":\"Principal Rao\"}";
        MvcResult r = perform(post("/api/v1/onboarding").contentType(MediaType.APPLICATION_JSON).content(body), adminToken);
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(201);
        UUID id = UUID.fromString(JsonPath.read(r.getResponse().getContentAsString(), "$.data.id"));
        expectOk(post("/api/v1/onboarding/" + id + "/submit"));
        return id;
    }

    private UUID planSelected(String name) throws Exception {
        UUID id = submitted(name);
        expectOk(post("/api/v1/onboarding/" + id + "/verify").contentType(MediaType.APPLICATION_JSON)
                .content("{\"verified\":true,\"notes\":\"ok\"}"));
        UUID planId = plan(id, true);
        expectOk(post("/api/v1/onboarding/" + id + "/select-plan").contentType(MediaType.APPLICATION_JSON)
                .content("{\"planId\":\"" + planId + "\"}"));
        return id;
    }

    /** An offered plan with (paid) or without (free) a price. */
    private UUID plan(UUID onboardingId, boolean paid) {
        return as(admin, () -> managementService.selectablePlans(onboardingId)).stream()
                .filter(p -> (p.basePrice().signum() > 0) == paid).findFirst()
                .orElseThrow(() -> new AssertionError("No " + (paid ? "paid" : "free") + " plan offered")).id();
    }

    private UUID paymentPending(String name) throws Exception {
        UUID id = planSelected(name);
        as(admin, () -> managementService.requestManualPayment(id, PaymentMethod.NEFT, null));
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.PAYMENT_PENDING);
        return id;
    }

    private UUID approved(String name) throws Exception {
        UUID id = planSelected(name);
        expectOk(post("/api/v1/onboarding/" + id + "/payment/waive").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"integration test waiver\"}"));
        expectOk(post("/api/v1/onboarding/" + id + "/approve"));
        assertThat(statusOf(id)).isEqualTo(OnboardingStatus.APPROVED);
        return id;
    }

    private MockHttpServletRequestBuilder webPost(MockHttpSession web, String code, String action) {
        return post("/app/onboarding/" + code + action).with(csrf()).session(web);
    }

    private Map<String, Object> flash(MockHttpServletRequestBuilder request) throws Exception {
        MvcResult r = mvc.perform(request).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getRequest().getRequestURI()).isEqualTo(302);
        return r.getFlashMap();
    }

    private void assertThatStatus(Runnable call) {
        try {
            call.run();
        } catch (RuntimeException expected) {
            return;
        }
        throw new AssertionError("Expected the call to be refused");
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

    private void expectOk(MockHttpServletRequestBuilder request) throws Exception {
        MvcResult r = perform(request, adminToken);
        assertThat(r.getResponse().getStatus())
                .as("%s %s -> %s", r.getRequest().getMethod(), r.getRequest().getRequestURI(), r.getResponse().getContentAsString())
                .isEqualTo(200);
    }

    private MvcResult perform(MockHttpServletRequestBuilder request, String bearer) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + bearer)).andReturn();
    }

    private int status(MockHttpServletRequestBuilder request, String bearer) throws Exception {
        return perform(request, bearer).getResponse().getStatus();
    }

    private OnboardingStatus statusOf(UUID id) {
        return onboardingRepository.findById(id).orElseThrow().getStatus();
    }

    private String codeOf(UUID id) {
        return onboardingRepository.findById(id).map(SchoolOnboarding::getOnboardingCode).orElseThrow();
    }

    private UUID schoolIdOf(UUID id) {
        return UUID.fromString(value("SELECT CAST(school_id AS varchar) FROM school_onboarding WHERE id = ?", id));
    }

    private PlatformUser user(PlatformRole role, UUID schoolId) {
        String id = shortId();
        PlatformUser user = new PlatformUser("USR-OM-" + id.toUpperCase(), role.name().toLowerCase() + "-" + id + "@onboarding.test",
                passwordHash, "Test", role.name(), "+919800000000", role, schoolId);
        return userRepository.save(user);
    }

    private void override(PlatformUser user, String permissionCode, String effect) {
        tx.executeWithoutResult(s -> jdbc.update(
                "INSERT INTO user_permission_override (user_id, permission_id, effect, reason) "
                        + "SELECT ?, id, ?, 'Step 3.4 test' FROM access_permission WHERE permission_code = ?",
                user.getId(), effect, permissionCode));
        effectiveAccessService.evict(user.getId());
    }

    private String token(PlatformUser user) {
        UUID sessionId = sessionService.open(user, null, Instant.now().plus(Duration.ofHours(1))).getId();
        return jwtTokenProvider.generateAccessToken(user.getId(), user.getEmail(), user.getUserCode(),
                user.getPlatformRole().name(), user.getSchoolId(), null, sessionId);
    }

    private MockHttpSession webLogin(PlatformUser user) throws Exception {
        MvcResult r = mvc.perform(post("/login").with(csrf())
                .param("email", user.getEmail()).param("password", PASSWORD)).andReturn();
        assertThat(r.getResponse().getRedirectedUrl()).as("login of " + user.getEmail()).isEqualTo("/app");
        return (MockHttpSession) r.getRequest().getSession(false);
    }

    private String value(String sql, Object arg) {
        return jdbc.queryForObject(sql, String.class, arg);
    }

    private long count(String sql) {
        Long n = jdbc.queryForObject(sql, Long.class);
        return n == null ? 0 : n;
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
