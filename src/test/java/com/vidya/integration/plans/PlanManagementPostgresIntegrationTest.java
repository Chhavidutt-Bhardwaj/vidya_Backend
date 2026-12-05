package com.vidya.integration.plans;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.master.subscription.dto.SubscribeSchoolRequest;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.PlanTier;
import com.vidya.master.subscription.management.PlanManagementViews;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Step 3.7: Subscription Plan Management end to end against PostgreSQL and Redis containers: real sign-in (form and
 * JWT), permissions from the database, method security, the real services, the {@code /api/v1/subscription-plans}
 * endpoints, the {@code /app/plans} pages, school subscriptions made through the real subscription service, the
 * entitlement service and the audit log. Every plan, school and account is created by the test in throw-away
 * containers.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@Testcontainers
class PlanManagementPostgresIntegrationTest {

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
        r.add("vidya.security.jwt.secret", () -> "step-3-7-plan-management-integration-test-secret-256-bits!!");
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

    // ================================================================== security

    @Test
    @DisplayName("REST: list, by id and by tier need SUBSCRIPTION_MANAGE + platform account; public catalogue endpoints are unchanged")
    void restScope() throws Exception {
        UUID planId = as(admin, () -> plans.createPlan(code(), terms("4999.00", Map.of())));
        PlatformUser community = user(PlatformRole.COMMUNITY_ADMIN);
        PlatformUser owner = user(PlatformRole.SCHOOL_OWNER);
        for (PlatformUser u : List.of(community, owner)) {
            override(u, "SUBSCRIPTION_MANAGE", "GRANT");
        }
        String platformStaff = token(user(PlatformRole.PLATFORM_STAFF));
        assertThat(status(get("/api/v1/subscription-plans"), null)).isEqualTo(401);
        for (String t : List.of(token(community), token(owner), platformStaff)) {
            for (MockHttpServletRequestBuilder r : List.of(get("/api/v1/subscription-plans"),
                    get("/api/v1/subscription-plans/" + planId), get("/api/v1/subscription-plans/tier/PRO"),
                    patch("/api/v1/subscription-plans/" + planId + "/publish"),
                    json(post("/api/v1/subscription-plans"), "{\"planCode\":\"FORGED\",\"name\":\"F\",\"billingCycle\":\"MONTHLY\",\"basePrice\":1,\"trialDays\":0}"))) {
                assertThat(status(r, t)).as(r.buildRequest(context.getServletContext()).getRequestURI()).isEqualTo(403);
            }
            // the public catalogue and quote endpoints keep working for any signed-in account, as before
            assertThat(status(get("/api/v1/subscription-plans/catalog"), t)).isEqualTo(200);
            assertThat(status(get("/api/v1/subscription-plans/features"), t)).isEqualTo(200);
        }
        assertThat(count("SELECT COUNT(*) FROM subscription_plan WHERE plan_code = 'FORGED'")).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM subscription_plan WHERE id = ?", String.class, planId)).isEqualTo("DRAFT");

        String adminToken = token(admin);
        assertThat(status(get("/api/v1/subscription-plans"), adminToken)).isEqualTo(200);
        assertThat(status(get("/api/v1/subscription-plans/" + planId), adminToken)).isEqualTo(200);
        assertThat(status(patch("/api/v1/subscription-plans/" + planId + "/publish"), adminToken)).isEqualTo(200);
        // publishing again is an invalid transition (422), not a silent re-activation
        assertThat(status(patch("/api/v1/subscription-plans/" + planId + "/publish"), adminToken)).isEqualTo(422);

        // Web pages: same rule.
        MockHttpSession web = webLogin(community);
        assertThat(mvc.perform(get("/app/plans").session(web)).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(get("/app/plans").session(webLogin(admin))).andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    // ================================================================== history

    @Test
    @DisplayName("New versions never touch a subscribed version: its row, entitlements, subscription and the school's access stay identical")
    void versioningPreservesCommercialHistory() {
        String code = code();
        UUID students = featureId("STUDENT_MANAGEMENT");
        UUID fees = featureId("FEES");
        UUID exams = featureId("EXAMINATION");
        UUID v1 = as(admin, () -> plans.createPlan(code, terms("4999.00", Map.of(students, 100, fees, 0))));
        as(admin, () -> plans.publish(v1, version(v1), false));
        UUID school = school();
        subscriptionService.subscribeSchool(new SubscribeSchoolRequest(school, v1, null, null, true, false));

        String planBefore = planTerms(v1);
        List<Map<String, Object>> featuresBefore = planFeatures(v1);
        Map<String, Object> subscriptionBefore = subscription(school);
        Set<String> accessBefore = entitlementService.getEnabledFeatureCodes(school);
        assertThat(accessBefore).contains("STUDENT_MANAGEMENT", "FEES").doesNotContain("EXAMINATION");

        // The subscribed version can no longer be edited; a new version is a copy.
        assertThatThrownBy(() -> as(admin, () -> {
            plans.updateDraft(v1, version(v1), terms("1.00", Map.of()));
            return null;
        })).isInstanceOf(BusinessException.class);
        UUID v2 = as(admin, () -> plans.createVersion(v1));
        assertThat(planFeatures(v2)).hasSameSizeAs(featuresBefore);
        assertThat(jdbc.queryForObject("SELECT version || ':' || status || ':' || base_price FROM subscription_plan WHERE id = ?",
                String.class, v2)).isEqualTo("2:DRAFT:4999.00");

        // Change price and every kind of entitlement on the draft, then publish it and retire v1.
        as(admin, () -> {
            plans.updateDraft(v2, version(v2), terms("5999.00", Map.of(students, 500, exams, 0)));
            return null;
        });
        String message = as(admin, () -> plans.publish(v2, version(v2), true));
        assertThat(message).contains("Deprecated v1");

        assertThat(jdbc.queryForObject("SELECT status FROM subscription_plan WHERE id = ?", String.class, v1)).isEqualTo("DEPRECATED");
        assertThat(planTerms(v1)).as("v1 commercial terms").isEqualTo(planBefore);
        assertThat(planFeatures(v1)).as("v1 entitlements").isEqualTo(featuresBefore);
        assertThat(subscription(school)).as("the school's subscription row").isEqualTo(subscriptionBefore);
        assertThat(entitlementService.getEnabledFeatureCodes(school)).as("the school's access").isEqualTo(accessBefore);
        assertThat(entitlementService.isFeatureEnabled(school, "EXAMINATION")).isFalse();

        // v2 has the new terms
        assertThat(jdbc.queryForObject("SELECT base_price FROM subscription_plan WHERE id = ?", BigDecimal.class, v2))
                .isEqualByComparingTo("5999.00");
        assertThat(jdbc.queryForList("SELECT f.feature_code || ':' || COALESCE(pf.usage_limit::text, '-') FROM subscription_plan_feature pf "
                + "JOIN subscription_feature f ON f.id = pf.feature_id WHERE pf.plan_id = ? ORDER BY 1", String.class, v2))
                .containsExactly("EXAMINATION:-", "STUDENT_MANAGEMENT:500");

        // audit: every change, with the platform admin as the actor
        List<String> audit = jdbc.queryForList("SELECT action || ':' || COALESCE(new_value->>'status', '') FROM audit_log "
                + "WHERE entity_type = 'SUBSCRIPTION_PLAN' AND entity_id IN (?, ?) AND performed_by = ? ORDER BY created_at",
                String.class, v1, v2, admin.getId());
        assertThat(audit).containsExactly("CREATE:DRAFT", "STATUS_CHANGE:ACTIVE", "CREATE:DRAFT", "UPDATE:",
                "STATUS_CHANGE:ACTIVE", "STATUS_CHANGE:DEPRECATED");
        assertThat(jdbc.queryForObject("SELECT new_value->>'supersededBy' FROM audit_log WHERE entity_id = ? AND action = 'STATUS_CHANGE' "
                + "AND new_value->>'status' = 'DEPRECATED'", String.class, v1)).isEqualTo(code + " v2");
        assertThat(jdbc.queryForObject("SELECT new_value->>'copiedFrom' FROM audit_log WHERE entity_id = ? AND action = 'CREATE'",
                String.class, v2)).isEqualTo(code + " v1");
        assertThat(jdbc.queryForObject("SELECT new_value->>'featuresRemoved' FROM audit_log WHERE entity_id = ? AND action = 'UPDATE'",
                String.class, v2)).isEqualTo("FEES");

        // the plan page shows all of it
        PlanManagementViews.PlanDetail d1 = as(admin, () -> plans.plan(v1).orElseThrow());
        assertThat(d1.subscriptionCount()).isEqualTo(1);
        assertThat(d1.editable()).isFalse();
        assertThat(d1.versions()).extracting(PlanManagementViews.VersionRow::version).containsExactly(2, 1);
        assertThat(d1.history()).isNotEmpty();
    }

    @Test
    @DisplayName("State transitions, edit rules, open drafts and the optimistic lock")
    void transitionsAndEditRules() {
        String code = code();
        UUID v1 = as(admin, () -> plans.createPlan(code, terms("100.00", Map.of())));
        long lock = version(v1);
        assertThatThrownBy(() -> as(admin, () -> {
            plans.deprecate(v1, lock);
            return null;
        })).isInstanceOf(InvalidStateTransitionException.class);
        assertThatThrownBy(() -> as(admin, () -> plans.createVersion(v1)))
                .isInstanceOf(BusinessException.class).hasMessageContaining("unused draft");
        assertThatThrownBy(() -> as(admin, () -> {
            plans.updateDraft(v1, lock + 5, terms("200.00", Map.of()));
            return null;
        })).isInstanceOf(ObjectOptimisticLockingFailureException.class);
        as(admin, () -> {
            plans.updateDraft(v1, lock, terms("200.00", Map.of()));
            return null;
        });
        assertThat(version(v1)).isGreaterThan(lock);
        assertThatThrownBy(() -> as(admin, () -> plans.publish(v1, lock, false)))
                .as("a stale publish form").isInstanceOf(ObjectOptimisticLockingFailureException.class);
        as(admin, () -> plans.publish(v1, version(v1), false));
        assertThatThrownBy(() -> as(admin, () -> plans.publish(v1, version(v1), false))).isInstanceOf(InvalidStateTransitionException.class);
        assertThatThrownBy(() -> as(admin, () -> {
            plans.updateDraft(v1, version(v1), terms("1.00", Map.of()));
            return null;
        })).isInstanceOf(BusinessException.class);

        UUID v2 = as(admin, () -> plans.createVersion(v1));
        assertThatThrownBy(() -> as(admin, () -> plans.createVersion(v1)))
                .isInstanceOf(BusinessException.class).hasMessageContaining("already a draft");
        String message = as(admin, () -> plans.publish(v2, version(v2), false));
        assertThat(message).contains("v1 stay active");
        assertThat(jdbc.queryForList("SELECT status FROM subscription_plan WHERE plan_code = ? ORDER BY version", String.class, code))
                .containsExactly("ACTIVE", "ACTIVE");
        as(admin, () -> {
            plans.deprecate(v1, version(v1));
            return null;
        });
        assertThatThrownBy(() -> as(admin, () -> plans.publish(v1, version(v1), false)))
                .as("a deprecated version is never brought back").isInstanceOf(InvalidStateTransitionException.class);
        assertThat(count("SELECT COUNT(*) FROM subscription_plan WHERE plan_code = '" + code + "'")).isEqualTo(2);
    }

    @Test
    @DisplayName("A draft that a school already subscribed to (existing acceptance rule) is not edited in place")
    void subscribedDraftIsNotEditable() {
        UUID draft = as(admin, () -> plans.createPlan(code(), terms("10.00", Map.of(featureId("ATTENDANCE"), 0))));
        // A subscription on a draft can no longer be created (Step 3.8); older data may still have one.
        legacySubscription(school(), draft);
        PlanManagementViews.PlanDetail d = as(admin, () -> plans.plan(draft).orElseThrow());
        assertThat(d.editable()).isFalse();
        assertThat(d.canCreateVersion()).isTrue();
        assertThatThrownBy(() -> as(admin, () -> {
            plans.updateDraft(draft, version(draft), terms("1.00", Map.of()));
            return null;
        })).isInstanceOf(BusinessException.class).hasMessageContaining("Subscriptions already use this version");
        assertThat(jdbc.queryForObject("SELECT base_price FROM subscription_plan WHERE id = ?", BigDecimal.class, draft))
                .isEqualByComparingTo("10.00");
    }

    // ================================================================== validation

    @Test
    @DisplayName("Server-side validation: inactive features, usage limits, currency, price, duplicates, codes and school references")
    void validation() throws Exception {
        UUID transport = featureId("TRANSPORT"); // seeded INACTIVE
        UUID students = featureId("STUDENT_MANAGEMENT");
        List<Supplier<Object>> refused = List.of(
                () -> plans.createPlan(code(), terms("1.00", Map.of(transport, 0))),
                () -> plans.createPlan(code(), terms("1.00", Map.of(students, -3))),
                () -> plans.createPlan(code(), new PlanTerms("X", null, BillingCycle.MONTHLY, new BigDecimal("1.00"), "USD", 0,
                        PlanTier.PRO, null, List.of())),
                () -> plans.createPlan(code(), terms("1.005", Map.of())),
                () -> plans.createPlan(code(), terms("-1", Map.of())),
                () -> plans.createPlan(code(), terms("10000000000", Map.of())),
                () -> plans.createPlan(code(), new PlanTerms("X", null, BillingCycle.MONTHLY, BigDecimal.ONE, "INR", 0, PlanTier.PRO,
                        null, List.of(new EntitlementCommand(students, null), new EntitlementCommand(students, 5)))),
                () -> plans.createPlan(code(), new PlanTerms(" ", null, BillingCycle.MONTHLY, BigDecimal.ONE, "INR", 0, PlanTier.PRO, null, List.of())),
                () -> plans.createPlan(code(), new PlanTerms("X", null, BillingCycle.MONTHLY, BigDecimal.ONE, "INR", -1, PlanTier.PRO, null, List.of())),
                () -> plans.createPlan("bad code!", terms("1.00", Map.of())),
                () -> plans.createPlan(code(), new PlanTerms("X", null, BillingCycle.MONTHLY, BigDecimal.ONE, "INR", 0, PlanTier.PRO,
                        null, List.of(new EntitlementCommand(UUID.randomUUID(), null)))),
                () -> plans.createCustomPlan(UUID.randomUUID(), terms("1.00", Map.of()), false));
        long before = count("SELECT COUNT(*) FROM subscription_plan");
        for (int i = 0; i < refused.size(); i++) {
            Supplier<Object> call = refused.get(i);
            assertThatThrownBy(() -> as(admin, call)).as("case " + i).isInstanceOf(BusinessException.class);
        }
        String existing = code();
        as(admin, () -> plans.createPlan(existing, terms("1.00", Map.of())));
        assertThatThrownBy(() -> as(admin, () -> plans.createPlan(existing, terms("2.00", Map.of()))))
                .isInstanceOf(DuplicateResourceException.class);
        assertThat(count("SELECT COUNT(*) FROM subscription_plan")).isEqualTo(before + 1);

        // REST create: the same checks, plus custom-plan school references (422, nothing saved)
        String t = token(admin);
        for (String body : List.of(
                "{\"planCode\":\"" + code() + "\",\"name\":\"X\",\"billingCycle\":\"MONTHLY\",\"basePrice\":1,\"trialDays\":0,\"targetSchoolId\":\"" + school() + "\"}",
                "{\"planCode\":\"" + code() + "\",\"name\":\"X\",\"billingCycle\":\"MONTHLY\",\"basePrice\":1,\"trialDays\":0,\"isCustom\":true}",
                "{\"planCode\":\"" + code() + "\",\"name\":\"X\",\"billingCycle\":\"MONTHLY\",\"basePrice\":1,\"trialDays\":0,\"isCustom\":true,\"targetSchoolId\":\"" + UUID.randomUUID() + "\"}",
                "{\"planCode\":\"" + code() + "\",\"name\":\"X\",\"billingCycle\":\"MONTHLY\",\"basePrice\":1,\"trialDays\":0,\"currency\":\"EUR\"}",
                "{\"planCode\":\"" + code() + "\",\"name\":\"X\",\"billingCycle\":\"MONTHLY\",\"basePrice\":1,\"trialDays\":0,\"features\":[{\"featureId\":\"" + transport + "\",\"included\":true}]}",
                "{\"planCode\":\"" + code() + "\",\"name\":\"X\",\"billingCycle\":\"MONTHLY\",\"basePrice\":1,\"trialDays\":0,\"features\":[{\"featureId\":\"" + students + "\",\"included\":true,\"usageLimit\":0}]}")) {
            assertThat(status(json(post("/api/v1/subscription-plans"), body), t)).as(body).isIn(400, 422);
        }
        assertThat(count("SELECT COUNT(*) FROM subscription_plan")).isEqualTo(before + 1);
        // a REST "next version" of a standard code cannot turn it into another school's custom plan
        assertThat(status(json(post("/api/v1/subscription-plans"), "{\"planCode\":\"" + existing
                + "\",\"name\":\"X\",\"billingCycle\":\"MONTHLY\",\"basePrice\":1,\"trialDays\":0,\"isCustom\":true,\"targetSchoolId\":\"" + school() + "\"}"), t))
                .isEqualTo(422);
        // a valid REST create still works as before: an existing code gets its next version
        assertThat(status(json(post("/api/v1/subscription-plans"), "{\"planCode\":\"" + existing
                + "\",\"name\":\"X2\",\"billingCycle\":\"MONTHLY\",\"basePrice\":2,\"trialDays\":0}"), t)).isEqualTo(201);
        assertThat(jdbc.queryForList("SELECT version FROM subscription_plan WHERE plan_code = ? ORDER BY version", Integer.class, existing))
                .containsExactly(1, 2);
    }

    @Test
    @DisplayName("A copied version keeps an entitlement that became inactive; it can stay on the draft but not be added")
    void inactiveFeaturesAreKeptNotAdded() {
        String code = code();
        UUID transport = featureId("TRANSPORT");
        UUID library = featureId("LIBRARY");
        UUID planId = UUID.randomUUID();
        write("INSERT INTO subscription_plan (id, plan_code, version, name, billing_cycle, base_price, currency, trial_days, status, "
                + "effective_from, tier, is_custom) VALUES (?, ?, 1, 'Legacy', 'MONTHLY', 10.00, 'INR', 0, 'ACTIVE', CURRENT_DATE, 'PRO', FALSE)",
                planId, code);
        write("INSERT INTO subscription_plan_feature (plan_id, feature_id, is_included, usage_limit) VALUES (?, ?, TRUE, 3)", planId, transport);
        UUID copy = as(admin, () -> plans.createVersion(planId));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM subscription_plan_feature WHERE plan_id = ? AND feature_id = ? AND usage_limit = 3",
                Long.class, copy, transport)).isEqualTo(1);
        as(admin, () -> {
            plans.updateDraft(copy, version(copy), terms("11.00", Map.of(transport, 4)));
            return null;
        });
        assertThatThrownBy(() -> as(admin, () -> {
            plans.updateDraft(copy, version(copy), terms("11.00", Map.of(transport, 4, library, 0)));
            return null;
        })).isInstanceOf(BusinessException.class).hasMessageContaining("LIBRARY");
    }

    // ================================================================== custom plans

    @Test
    @DisplayName("Custom plans publish at once; older custom plans of the school are deprecated only when asked, subscriptions untouched")
    void customPlans() {
        UUID school = school();
        UUID first = as(admin, () -> plans.createCustomPlan(school, terms("30000.00", Map.of(featureId("FEES"), 0)), true));
        assertThat(jdbc.queryForObject("SELECT status || ':' || is_custom || ':' || tier FROM subscription_plan WHERE id = ?", String.class, first))
                .isEqualTo("ACTIVE:true:CUSTOM");
        subscriptionService.subscribeSchool(new SubscribeSchoolRequest(school, first, null, null, false, false));
        Map<String, Object> subscriptionBefore = subscription(school);
        String firstTerms = planTerms(first);

        UUID second = as(admin, () -> plans.createCustomPlan(school, terms("28000.00", Map.of(featureId("FEES"), 0)), false));
        assertThat(jdbc.queryForObject("SELECT status FROM subscription_plan WHERE id = ?", String.class, first)).isEqualTo("ACTIVE");
        UUID third = as(admin, () -> plans.createCustomPlan(school, terms("27000.00", Map.of(featureId("FEES"), 0)), true));
        assertThat(jdbc.queryForList("SELECT status FROM subscription_plan WHERE id IN (?, ?) ORDER BY version", String.class, first, second))
                .containsExactly("DEPRECATED", "DEPRECATED");
        assertThat(jdbc.queryForObject("SELECT status FROM subscription_plan WHERE id = ?", String.class, third)).isEqualTo("ACTIVE");
        assertThat(planTerms(first)).isEqualTo(firstTerms);
        assertThat(subscription(school)).isEqualTo(subscriptionBefore);
        assertThat(entitlementService.isFeatureEnabled(school, "FEES")).isTrue();
        assertThat(jdbc.queryForObject("SELECT new_value->>'olderVersionsDeprecated' FROM audit_log WHERE entity_id = ? AND action = 'CREATE'",
                String.class, third)).contains("v1", "v2");

        PlanManagementViews.CustomPlanContext ctx = as(admin, () -> plans.customPlanContext(
                jdbc.queryForObject("SELECT school_code FROM school WHERE id = ?", String.class, school)).orElseThrow());
        assertThat(ctx.activeCustomPlans()).extracting(PlanManagementViews.VersionRow::id).containsExactly(third);
    }

    // ================================================================== web, N+1, concurrency

    @Test
    @DisplayName("Web: create, edit and publish through the pages with CSRF; the audit actor is the signed-in user")
    void webFlow() throws Exception {
        MockHttpSession web = webLogin(admin);
        String code = code();
        UUID students = featureId("STUDENT_MANAGEMENT");
        assertThat(page(web, "/app/plans")).contains("data-plan=\"BASIC-v1\"");
        MvcResult created = mvc.perform(post("/app/plans").with(csrf()).session(web).param("code", code).param("name", "Web plan")
                .param("price", "1,499.00").param("cycle", "QUARTERLY").param("currency", "INR").param("trialDays", "7").param("tier", "STARTER")
                .param("feature", students.toString()).param("limit_" + students, "250")).andReturn();
        assertThat(created.getResponse().getStatus()).isEqualTo(302);
        UUID id = UUID.fromString(created.getResponse().getRedirectedUrl().substring("/app/plans/".length()));
        String detail = page(web, "/app/plans/" + id);
        assertThat(detail).contains("INR 1,499.00", "per quarter", "Limit: 250", "data-action=\"PUBLISH\"");
        assertThat(page(web, "/app/plans/" + id + "/edit")).contains("value=\"1499.00\"");

        // without CSRF nothing changes
        mvc.perform(post("/app/plans/" + id + "/publish").session(web).param("version", String.valueOf(version(id))));
        assertThat(jdbc.queryForObject("SELECT status FROM subscription_plan WHERE id = ?", String.class, id)).isEqualTo("DRAFT");

        MvcResult published = mvc.perform(post("/app/plans/" + id + "/publish").with(csrf()).session(web)
                .param("version", String.valueOf(version(id))).param("deprecateOlder", "true")).andReturn();
        assertThat(published.getFlashMap().get("flashSuccess")).asString().contains(code + " v1 published.");
        assertThat(jdbc.queryForObject("SELECT status FROM subscription_plan WHERE id = ?", String.class, id)).isEqualTo("ACTIVE");
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'SUBSCRIPTION_PLAN' AND entity_id = '" + id
                + "' AND performed_by = '" + admin.getId() + "'")).isEqualTo(2);

        // a published version cannot be edited through the page either
        MvcResult edit = mvc.perform(post("/app/plans/" + id).with(csrf()).session(web).param("version", String.valueOf(version(id)))
                .param("name", "Hacked").param("price", "1").param("cycle", "MONTHLY")).andReturn();
        assertThat(edit.getResponse().getStatus()).isEqualTo(302);
        assertThat(jdbc.queryForObject("SELECT name || ':' || base_price FROM subscription_plan WHERE id = ?", String.class, id))
                .isEqualTo("Web plan:1499.00");

        // comparison
        UUID basic = jdbc.queryForObject("SELECT id FROM subscription_plan WHERE plan_code = 'BASIC' AND version = 1", UUID.class);
        assertThat(page(web, "/app/plans/compare?ids=" + basic + "&ids=" + id)).contains("data-plan=\"BASIC-v1\"", "Up to 250");
    }

    @Test
    @DisplayName("No N+1: the directory and the REST list use the same number of statements for 10 and 20 plans")
    void constantQueries() throws Exception {
        String tag = "NQ" + shortId().toUpperCase();
        UUID students = featureId("STUDENT_MANAGEMENT");
        UUID fees = featureId("FEES");
        for (int i = 0; i < 20; i++) {
            String c = tag + "_" + i;
            UUID id = as(admin, () -> plans.createPlan(c, terms("10.00", Map.of(students, 0, fees, 5))));
            if (i % 2 == 0) {
                legacySubscription(school(), id);
            }
        }
        MockHttpSession web = webLogin(admin);
        String t = token(admin);
        Statistics stats = masterEmf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            webStatements(stats, web, tag, 10);
            long small = webStatements(stats, web, tag, 10);
            long large = webStatements(stats, web, tag, 20);
            assertThat(large).as("directory statements for 20 rows vs 10 rows").isEqualTo(small);

            apiStatements(stats, t, 10);
            long apiSmall = apiStatements(stats, t, 10);
            long apiLarge = apiStatements(stats, t, 20);
            assertThat(apiLarge).as("REST list statements for 20 plans vs 10").isEqualTo(apiSmall);
        } finally {
            stats.setStatisticsEnabled(false);
        }
    }

    @Test
    @DisplayName("Concurrent 'create new version' of the same plan: exactly one draft version is created")
    void concurrentNewVersion() throws Exception {
        String code = code();
        UUID v1 = as(admin, () -> plans.createPlan(code, terms("10.00", Map.of())));
        as(admin, () -> plans.publish(v1, version(v1), false));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Object>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        return as(admin, () -> plans.createVersion(v1));
                    } catch (RuntimeException ex) {
                        return ex;
                    }
                }));
            }
            start.countDown();
            long ok = 0;
            for (Future<Object> f : results) {
                if (f.get(60, TimeUnit.SECONDS) instanceof UUID) {
                    ok++;
                }
            }
            assertThat(ok).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForList("SELECT version || ':' || status FROM subscription_plan WHERE plan_code = ? ORDER BY version",
                String.class, code)).containsExactly("1:ACTIVE", "2:DRAFT");
        assertThat(planTerms(v1)).contains("10.00");
    }

    // ================================================================== fixtures

    private long webStatements(Statistics stats, MockHttpSession web, String tag, int size) throws Exception {
        stats.clear();
        MvcResult r = mvc.perform(get("/app/plans").param("q", tag).param("size", String.valueOf(size)).session(web)).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(r.getResponse().getContentAsString().split("data-plan=\"", -1).length - 1).isEqualTo(size);
        return stats.getPrepareStatementCount();
    }

    private long apiStatements(Statistics stats, String bearer, int size) throws Exception {
        stats.clear();
        MvcResult r = mvc.perform(get("/api/v1/subscription-plans").param("size", String.valueOf(size)).param("sort", "createdAt,desc")
                .header("Authorization", "Bearer " + bearer)).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(r.getResponse().getContentAsString()).contains("\"features\"");
        return stats.getPrepareStatementCount();
    }

    /** Included features with their usage limit; 0 stands for "unlimited" (null), negative values test validation. */
    private static PlanTerms terms(String price, Map<UUID, Integer> features) {
        List<EntitlementCommand> e = features.entrySet().stream()
                .map(x -> new EntitlementCommand(x.getKey(), x.getValue() == 0 ? null : x.getValue()))
                .toList();
        return new PlanTerms("Plan " + price, "Test plan", BillingCycle.MONTHLY, new BigDecimal(price), "INR", 14, PlanTier.PRO,
                LocalDate.now(), e);
    }

    private String code() {
        return "IT_" + shortId().toUpperCase();
    }

    private long version(UUID planId) {
        Long v = jdbc.queryForObject("SELECT version_lock FROM subscription_plan WHERE id = ?", Long.class, planId);
        return v == null ? 0 : v;
    }

    private UUID featureId(String code) {
        return jdbc.queryForObject("SELECT id FROM subscription_feature WHERE feature_code = ?", UUID.class, code);
    }

    /** The commercial terms of a plan row (lifecycle columns such as status, effective_to and the lock excluded). */
    private String planTerms(UUID planId) {
        return jdbc.queryForObject("SELECT plan_code || '|' || version || '|' || name || '|' || COALESCE(description, '') || '|' || "
                + "billing_cycle || '|' || base_price || '|' || currency || '|' || trial_days || '|' || tier || '|' || is_custom || '|' || "
                + "COALESCE(target_school_id::text, '') || '|' || effective_from FROM subscription_plan WHERE id = ?", String.class, planId);
    }

    private List<Map<String, Object>> planFeatures(UUID planId) {
        return jdbc.queryForList("SELECT id, feature_id, is_included, usage_limit, created_at FROM subscription_plan_feature "
                + "WHERE plan_id = ? ORDER BY feature_id", planId);
    }

    private Map<String, Object> subscription(UUID schoolId) {
        return jdbc.queryForMap("SELECT * FROM school_subscription WHERE school_id = ? ORDER BY created_at LIMIT 1", schoolId);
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
        UUID schoolId = role.getScope().isSchoolBound() ? school() : null;
        PlatformUser user = new PlatformUser("USR-PM-" + id.toUpperCase(), role.name().toLowerCase() + "-" + id + "@plans.test",
                passwordHash, "Test", role.name(), "+919800000000", role, schoolId);
        return userRepository.save(user);
    }

    /** A subscription row as older code wrote it (on any plan status), inserted directly. */
    private void legacySubscription(UUID schoolId, UUID planId) {
        write("INSERT INTO school_subscription (subscription_code, school_id, plan_id, plan_code, plan_version, start_date, "
                        + "end_date, billing_cycle, base_amount, discount_amount, tax_amount, final_amount, currency, status, auto_renew) "
                        + "SELECT ?, ?, id, plan_code, version, CURRENT_DATE, CURRENT_DATE + 30, billing_cycle, base_price, 0, 0, "
                        + "base_price, currency, 'ACTIVE', false FROM subscription_plan WHERE id = ?",
                "SUB-LEG-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(), schoolId, planId);
    }

    private UUID school() {
        UUID id = UUID.randomUUID();
        String code = "PMSCH" + id.toString().substring(0, 8).toUpperCase();
        write("INSERT INTO school (id, school_code, school_name, email, status) VALUES (?, ?, ?, ?, 'ACTIVE')",
                id, code, "Plan Management School " + code, code.toLowerCase() + "@school.test");
        return id;
    }

    private void override(PlatformUser user, String permissionCode, String effect) {
        write("INSERT INTO user_permission_override (user_id, permission_id, effect, reason) "
                + "SELECT ?, id, ?, 'Step 3.7 test' FROM access_permission WHERE permission_code = ?", user.getId(), effect, permissionCode);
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
