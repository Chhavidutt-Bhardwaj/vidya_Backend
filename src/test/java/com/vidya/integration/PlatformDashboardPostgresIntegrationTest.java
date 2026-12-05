package com.vidya.integration;

import com.vidya.master.analytics.dto.PlatformDashboard;
import com.vidya.master.analytics.dto.PlatformDashboard.Kpi;
import com.vidya.master.analytics.dto.PlatformDashboard.RevenueOverview;
import com.vidya.master.analytics.dto.PlatformDashboard.Stage;
import com.vidya.master.analytics.service.PlatformDashboardService;
import com.vidya.security.access.service.EffectiveAccess;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.user.PlatformUserDetails;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Step 3.2: the Platform dashboard against a real PostgreSQL master database (all migrations
 * applied). Verifies the SQL, that KPIs are the real row counts, that the number of SQL statements
 * does not grow with the data (no N+1), and that method security is applied by the real proxy.
 *
 * <p>Only rows whose codes start with {@value #PREFIX} are created and removed; this is a
 * throwaway container, never a real database.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@Testcontainers
class PlatformDashboardPostgresIntegrationTest {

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
        r.add("vidya.security.jwt.secret", () -> "step-3-2-integration-test-secret-key-at-least-256-bits-long!!");
    }

    private static final String PREFIX = "DSHT";
    private static final Set<String> FULL = Set.of("DASHBOARD_READ", "SCHOOL_READ", "SUBSCRIPTION_READ",
            "PAYMENT_READ", "ONBOARDING_READ", "USER_READ");
    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    @Autowired private PlatformDashboardService service;
    @Autowired @Qualifier("masterDataSource") private DataSource masterDataSource;
    @Autowired @Qualifier("masterEntityManagerFactory") private EntityManagerFactory masterEmf;
    @Autowired @Qualifier("masterTransactionManager") private PlatformTransactionManager masterTx;

    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private UUID planId;
    private String planCode;
    private int planVersion;
    private String planName;
    private int seq;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(masterDataSource);
        tx = new TransactionTemplate(masterTx);
        cleanUp();
        Map<String, Object> plan = jdbc.queryForMap(
                "SELECT id, plan_code, version, name FROM subscription_plan ORDER BY plan_code, version LIMIT 1");
        planId = (UUID) plan.get("id");
        planCode = (String) plan.get("plan_code");
        planVersion = ((Number) plan.get("version")).intValue();
        planName = (String) plan.get("name");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        cleanUp();
    }

    /** The master pool does not auto-commit: run each write in its own committed transaction. */
    private void write(String sql, Object... args) {
        tx.executeWithoutResult(status -> jdbc.update(sql, args));
    }

    private void cleanUp() {
        write("DELETE FROM onboarding_activity WHERE onboarding_id IN "
                + "(SELECT id FROM school_onboarding WHERE onboarding_code LIKE ?)", PREFIX + "%");
        write("DELETE FROM payment_transaction WHERE transaction_code LIKE ?", PREFIX + "%");
        write("DELETE FROM school_subscription WHERE subscription_code LIKE ?", PREFIX + "%");
        write("DELETE FROM school_onboarding WHERE onboarding_code LIKE ?", PREFIX + "%");
        write("DELETE FROM school WHERE school_code LIKE ?", PREFIX + "%");
    }

    // ================================================================== real data

    @Test
    @DisplayName("KPIs, subscriptions, payments and onboarding are the real rows; simulated money is not revenue")
    void figuresComeFromRealRows() {
        authenticateAs(PlatformRole.PLATFORM_SUPER_ADMIN, FULL, true);
        PlatformDashboard before = service.build(currentViewer());
        // Migrations seed schools and plans, but no subscriptions, payments or onboarding.
        assertThat(before.subscriptions().data().total()).isZero();
        assertThat(before.revenue().data().anyPayments()).isFalse();
        assertThat(before.onboarding().data().total()).isZero();

        LocalDate today = LocalDate.now(ZONE);
        UUID active1 = school("ACTIVE", Instant.now().minus(3, ChronoUnit.MINUTES));
        UUID active2 = school("ACTIVE", Instant.now().minus(2, ChronoUnit.MINUTES));
        UUID suspended = school("SUSPENDED", Instant.now().minus(1, ChronoUnit.MINUTES));
        UUID pending = school("PENDING", Instant.now());

        subscription(active1, "ACTIVE", today.minusMonths(11), today.plusDays(10));   // ends within 30 days
        subscription(active2, "TRIAL", today.minusDays(5), today.plusDays(90));
        subscription(suspended, "EXPIRED", today.minusYears(1), today.minusDays(1));
        subscription(active1, "EXPIRED", today.minusYears(2), today.minusYears(1));     // older, superseded

        payment(active1, "SUCCESS", "MANUAL", "12500.00");
        payment(active2, "SUCCESS", "RAZORPAY", "99000.00");                           // simulated gateway
        payment(active2, "PENDING", "CASHFREE", "500.00");
        payment(suspended, "FAILED", "RAZORPAY", "750.00");

        UUID onb1 = onboarding(pending, "PAYMENT_PENDING");
        onboarding(suspended, "PROVISIONING_FAILED");
        onboarding(active2, "ACTIVE");
        activity(onb1, "STATUS_CHANGED", "SUBMITTED", "VERIFIED");

        PlatformDashboard d = service.build(currentViewer());

        Map<String, Long> k = kpis(d);
        Map<String, Long> b = kpis(before);
        assertThat(k.get("schools-total") - b.get("schools-total")).isEqualTo(4);
        assertThat(k.get("schools-active") - b.get("schools-active")).isEqualTo(2);
        assertThat(k.get("schools-inactive") - b.get("schools-inactive")).isEqualTo(1);
        assertThat(k.get("onboarding-open")).isEqualTo(1);
        assertThat(k.get("subscriptions-active")).isEqualTo(1);
        assertThat(k.get("subscriptions-expired")).isEqualTo(2);
        assertThat(k.get("users")).isEqualTo(jdbc.queryForObject("SELECT COUNT(*) FROM platform_user", Long.class));

        var subs = d.subscriptions().data();
        assertThat(subs.total()).isEqualTo(4);
        assertThat(subs.trial()).isEqualTo(1);
        assertThat(subs.expiringSoon()).isEqualTo(1);
        assertThat(subs.distribution()).singleElement().satisfies(p -> {
            assertThat(p.name()).isEqualTo(planName);
            assertThat(p.count()).isEqualTo(2);
            assertThat(p.percent()).isEqualTo(100);
        });
        assertThat(subs.plans()).isNotEmpty();

        var recent = d.schools().data().recent();
        assertThat(recent.getFirst().code()).isEqualTo(PREFIX + "04");          // newest first
        assertThat(recent).filteredOn(r -> r.code().equals(PREFIX + "01")).singleElement()
                .satisfies(r -> assertThat(r.subscription()).isEqualTo("Active"));  // ACTIVE beats older EXPIRED
        assertThat(recent).filteredOn(r -> r.code().equals(PREFIX + "04")).singleElement()
                .satisfies(r -> assertThat(r.subscription()).isEqualTo("None"));

        RevenueOverview r = d.revenue().data();
        assertThat(r.gatewaysLive()).isFalse();
        assertThat(r.collected()).isEqualTo("₹12,500.00");
        assertThat(r.collectedThisMonth()).isEqualTo("₹12,500.00");
        assertThat(r.gatewayTest()).isEqualTo("₹99,000.00");
        assertThat(r.gatewayTestCount()).isEqualTo(1);
        assertThat(r.pendingCount()).isEqualTo(1);
        assertThat(r.failedCount()).isEqualTo(1);
        assertThat(r.months().getLast().collected()).isEqualTo("₹12,500.00");
        assertThat(r.months().getLast().gatewayTest()).isEqualTo("₹99,000.00");

        var o = d.onboarding().data();
        assertThat(o.total()).isEqualTo(3);
        assertThat(o.stages()).filteredOn(s -> s.key().equals("payment")).extracting(Stage::count).containsExactly(1L);
        assertThat(o.stages()).filteredOn(s -> s.key().equals("failed")).extracting(Stage::count).containsExactly(1L);
        assertThat(o.stages()).filteredOn(s -> s.key().equals("activated")).extracting(Stage::count).containsExactly(1L);
        assertThat(o.states()).extracting(Stage::key)
                .containsExactly("PAYMENT_PENDING", "ACTIVE", "PROVISIONING_FAILED");

        assertThat(d.activity().data()).singleElement().satisfies(a -> {
            assertThat(a.subject()).isEqualTo(PREFIX + " School 04");
            assertThat(a.description()).isEqualTo("Submitted → Verified");
        });
    }

    // ================================================================== no N+1

    @Test
    @DisplayName("Statement count is the same for 3 and 30 schools (no per-row queries, no tenant DB)")
    void statementCountDoesNotGrowWithData() {
        authenticateAs(PlatformRole.PLATFORM_SUPER_ADMIN, FULL, true);
        Statistics stats = masterEmf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            addSchoolsWithData(3);
            long small = statementsFor(stats);

            addSchoolsWithData(27);
            long large = statementsFor(stats);

            assertThat(large).isEqualTo(small);
            // schools 3 + subscriptions 4 + payments 2 + onboarding 1 + activity 1 + users 1
            assertThat(small).isEqualTo(12);
        } finally {
            stats.setStatisticsEnabled(false);
        }
    }

    @Test
    @DisplayName("A viewer with only DASHBOARD_READ triggers no data queries at all")
    void noPermissionsNoQueries() {
        authenticateAs(PlatformRole.PLATFORM_ADMIN, Set.of("DASHBOARD_READ"), false);
        Statistics stats = masterEmf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            assertThat(statementsFor(stats)).isZero();
        } finally {
            stats.setStatisticsEnabled(false);
        }
    }

    // ================================================================== method security (real proxy)

    @Test
    @DisplayName("The real service bean refuses school accounts and platform users without DASHBOARD_READ")
    void methodSecurity() {
        authenticateAs(PlatformRole.SCHOOL_ADMIN, FULL, false);
        assertThatThrownBy(() -> service.build(currentViewer())).isInstanceOf(AccessDeniedException.class);

        authenticateAs(PlatformRole.PLATFORM_STAFF, Set.of("SCHOOL_READ", "PAYMENT_READ"), false);
        assertThatThrownBy(() -> service.build(currentViewer())).isInstanceOf(AccessDeniedException.class);

        authenticateAs(PlatformRole.PLATFORM_ADMIN, FULL, false);
        assertThat(service.build(currentViewer()).schools()).isNotNull();
    }

    // ================================================================== helpers

    private long statementsFor(Statistics stats) {
        stats.clear();
        service.build(currentViewer());
        return stats.getPrepareStatementCount();
    }

    private void addSchoolsWithData(int n) {
        LocalDate today = LocalDate.now(ZONE);
        for (int i = 0; i < n; i++) {
            UUID s = school("ACTIVE", Instant.now());
            subscription(s, "ACTIVE", today.minusMonths(1), today.plusMonths(11));
            payment(s, "SUCCESS", "MANUAL", "1000.00");
            UUID o = onboarding(s, "ACTIVE");
            activity(o, "STATUS_CHANGED", "PROVISIONED", "ACTIVE");
        }
    }

    private static Map<String, Long> kpis(PlatformDashboard d) {
        return d.kpis().stream().collect(Collectors.toMap(Kpi::key, Kpi::value));
    }

    private UUID school(String status, Instant createdAt) {
        UUID id = UUID.randomUUID();
        String code = PREFIX + String.format("%02d", ++seq);
        write("INSERT INTO school (id, school_code, school_name, email, status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                id, code, PREFIX + " School " + String.format("%02d", seq), code.toLowerCase() + "@school.test",
                status, Timestamp.from(createdAt), Timestamp.from(createdAt));
        return id;
    }

    private void subscription(UUID schoolId, String status, LocalDate start, LocalDate end) {
        write("INSERT INTO school_subscription (id, subscription_code, school_id, plan_id, plan_code, plan_version, "
                        + "start_date, end_date, billing_cycle, base_amount, final_amount, status) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ANNUAL', 1000, 1000, ?)",
                UUID.randomUUID(), PREFIX + "-SUB-" + UUID.randomUUID(), schoolId, planId, planCode, planVersion,
                Date.valueOf(start), Date.valueOf(end), status);
    }

    private void payment(UUID schoolId, String status, String provider, String amount) {
        String code = PREFIX + "-PAY-" + UUID.randomUUID();
        write("INSERT INTO payment_transaction (id, transaction_code, school_id, amount, currency, payment_provider, "
                        + "idempotency_key, status, completed_at) VALUES (?, ?, ?, ?::numeric, 'INR', ?, ?, ?, ?)",
                UUID.randomUUID(), code, schoolId, amount, provider, code, status,
                "SUCCESS".equals(status) ? Timestamp.from(Instant.now()) : null);
    }

    private UUID onboarding(UUID schoolId, String status) {
        UUID id = UUID.randomUUID();
        write("INSERT INTO school_onboarding (id, onboarding_code, school_id, status) VALUES (?, ?, ?, ?)",
                id, PREFIX + "-ONB-" + UUID.randomUUID(), schoolId, status);
        return id;
    }

    private void activity(UUID onboardingId, String action, String from, String to) {
        write("INSERT INTO onboarding_activity (id, onboarding_id, action, previous_status, new_status, "
                        + "performed_by_type) VALUES (?, ?, ?, ?, ?, 'PLATFORM_USER')",
                UUID.randomUUID(), onboardingId, action, from, to);
    }

    private PlatformUserDetails viewer;

    private PlatformUserDetails currentViewer() {
        return viewer;
    }

    private void authenticateAs(PlatformRole role, Set<String> permissions, boolean superUser) {
        UUID id = UUID.randomUUID();
        boolean schoolBound = role.getScope().isSchoolBound();
        UUID schoolId = schoolBound ? UUID.randomUUID() : null;
        PlatformUser u = mock(PlatformUser.class);
        when(u.getId()).thenReturn(id);
        when(u.getEmail()).thenReturn("viewer@dashboard.test");
        when(u.getPlatformRole()).thenReturn(role);
        when(u.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(u.getSchoolId()).thenReturn(schoolId);
        EffectiveAccess access = new EffectiveAccess(id, role, role.getScope(), schoolId, Set.of(role.name()),
                Set.of(role.name()), permissions, Set.of(), superUser, Instant.now());
        viewer = new PlatformUserDetails(u, schoolBound ? "t1" : null, access, UUID.randomUUID());
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(viewer, null, viewer.getAuthorities()));
    }
}
