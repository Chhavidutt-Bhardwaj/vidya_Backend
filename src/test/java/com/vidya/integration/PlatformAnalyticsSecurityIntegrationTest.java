package com.vidya.integration;

import com.jayway.jsonpath.JsonPath;
import com.vidya.master.analytics.controller.AnalyticsController;
import com.vidya.master.analytics.service.AnalyticsService;
import com.vidya.master.analytics.service.AnalyticsServiceImpl;
import com.vidya.security.access.service.EffectiveAccessService;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.jwt.JwtTokenProvider;
import com.vidya.security.repository.PlatformUserRepository;
import com.vidya.security.session.service.SessionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Task 3.2.1: authorization of the platform analytics API ({@code /api/v1/analytics/**}).
 *
 * <p>Boots the full application against PostgreSQL and Redis containers: real JWT authentication,
 * server-side sessions, the database-driven permission resolver (roles, overrides, Super Admin
 * grant-all), the tenant filter and method security. Users are real {@code platform_user} rows whose
 * permissions come from the migrated role tables; nothing about access is mocked.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@Testcontainers
class PlatformAnalyticsSecurityIntegrationTest {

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
        r.add("vidya.security.jwt.secret", () -> "task-3-2-1-analytics-security-test-secret-at-least-256-bits!!");
    }

    private static final List<String> ENDPOINTS = List.of(
            "/api/v1/analytics/kpis",
            "/api/v1/analytics/revenue-trends?months=3",
            "/api/v1/analytics/onboarding-funnel");

    @Autowired private WebApplicationContext context;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private SessionService sessionService;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private PlatformUserRepository userRepository;
    @Autowired private EffectiveAccessService effectiveAccessService;
    @Autowired private AnalyticsService analyticsService;
    @Autowired @Qualifier("masterDataSource") private DataSource masterDataSource;
    @Autowired @Qualifier("masterTransactionManager") private PlatformTransactionManager masterTx;

    private MockMvc mvc;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private String passwordHash;
    private UUID schoolA;
    private UUID schoolB;

    @BeforeEach
    void setUp() {
        // Same order as the servlet container: Spring Security chain, then TenantResolutionFilter.
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class),
                        context.getBean(com.vidya.tenant.resolver.TenantResolutionFilter.class))
                .build();
        jdbc = new JdbcTemplate(masterDataSource);
        tx = new TransactionTemplate(masterTx);
        if (passwordHash == null) {
            passwordHash = passwordEncoder.encode("Password@123");
        }
        schoolA = school("A");
        schoolB = school("B");
    }

    // ================================================================== authorized

    @Test
    @DisplayName("Super Admin can read every analytics endpoint")
    void superAdminAllowed() throws Exception {
        String token = token(user(PlatformRole.PLATFORM_SUPER_ADMIN, null));
        for (String url : ENDPOINTS) {
            assertThat(status(url, token)).as(url).isEqualTo(200);
        }
    }

    @Test
    @DisplayName("Platform Admin (DASHBOARD_READ + module permissions from its role) can read every endpoint")
    void platformAdminAllowed() throws Exception {
        String token = token(user(PlatformRole.PLATFORM_ADMIN, null));
        for (String url : ENDPOINTS) {
            assertThat(status(url, token)).as(url).isEqualTo(200);
        }
    }

    @Test
    @DisplayName("Existing functionality: figures still match the master database")
    void figuresStillCorrect() throws Exception {
        String token = token(user(PlatformRole.PLATFORM_SUPER_ADMIN, null));

        String kpis = body("/api/v1/analytics/kpis", token);
        assertThat(((Number) JsonPath.read(kpis, "$.data.totalSchools")).longValue())
                .isEqualTo(count("SELECT COUNT(*) FROM school"));
        assertThat(((Number) JsonPath.read(kpis, "$.data.totalUsers")).longValue())
                .isEqualTo(count("SELECT COUNT(*) FROM platform_user"));

        List<?> months = JsonPath.read(body("/api/v1/analytics/revenue-trends?months=3", token), "$.data");
        assertThat(months).hasSize(3);

        String funnel = body("/api/v1/analytics/onboarding-funnel", token);
        assertThat(((Number) JsonPath.read(funnel, "$.data.totalApplications")).longValue())
                .isEqualTo(count("SELECT COUNT(*) FROM school_onboarding"));
    }

    // ================================================================== denied

    @Test
    @DisplayName("Platform staff (no DASHBOARD_READ) are denied with 403 and receive no data")
    void platformStaffDenied() throws Exception {
        assertDeniedEverywhere(token(user(PlatformRole.PLATFORM_STAFF, null)));
    }

    @ParameterizedTest(name = "{0} is denied")
    @EnumSource(value = PlatformRole.class, names = {
            "SCHOOL_OWNER", "SCHOOL_ADMIN", "PRINCIPAL", "COORDINATOR", "TEACHER", "ACCOUNTS", "PARENT", "STUDENT"})
    @DisplayName("School and portal accounts are denied, including roles that hold DASHBOARD_READ / PAYMENT_READ")
    void schoolAccountsDenied(PlatformRole role) throws Exception {
        assertDeniedEverywhere(token(user(role, schoolA)));
    }

    @Test
    @DisplayName("Community accounts are denied")
    void communityDenied() throws Exception {
        assertDeniedEverywhere(token(user(PlatformRole.COMMUNITY_ADMIN, null)));
    }

    @Test
    @DisplayName("No token, a malformed token or a forged token: 401, no data")
    void missingAuthentication() throws Exception {
        for (String url : ENDPOINTS) {
            MvcResult none = mvc.perform(get(url)).andReturn();
            assertThat(none.getResponse().getStatus()).as(url).isEqualTo(401);
            assertNoData(none);

            assertThat(status(url, "not-a-jwt")).as(url).isEqualTo(401);
            assertThat(status(url, "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ4In0.c2lnbmF0dXJl")).as(url).isEqualTo(401);
        }
    }

    @Test
    @DisplayName("Role, permission, user and scope values in parameters or headers are ignored")
    void requestManipulationIgnored() throws Exception {
        PlatformUser superAdmin = user(PlatformRole.PLATFORM_SUPER_ADMIN, null);
        for (PlatformUser attacker : List.of(user(PlatformRole.SCHOOL_OWNER, schoolA), user(PlatformRole.PLATFORM_STAFF, null))) {
            String token = token(attacker);
            for (String url : ENDPOINTS) {
                MvcResult r = mvc.perform(withToken(get(url), token)
                                .param("role", "PLATFORM_SUPER_ADMIN")
                                .param("platformRole", "PLATFORM_SUPER_ADMIN")
                                .param("permissions", "DASHBOARD_READ,PAYMENT_READ,SUBSCRIPTION_READ,ONBOARDING_READ")
                                .param("authorities", "DASHBOARD_READ")
                                .param("scope", "PLATFORM")
                                .param("userId", superAdmin.getId().toString())
                                .header("X-User-Role", "PLATFORM_SUPER_ADMIN")
                                .header("X-Permissions", "DASHBOARD_READ")
                                .header("X-User-Id", superAdmin.getId().toString())
                                .header("X-Scope", "PLATFORM"))
                        .andReturn();
                assertThat(r.getResponse().getStatus()).as("%s as %s", url, attacker.getPlatformRole()).isEqualTo(403);
                assertNoData(r);
            }
        }
    }

    @Test
    @DisplayName("A role claim forged into a validly signed token is ignored: access comes from the database")
    void tokenRoleClaimIgnored() throws Exception {
        PlatformUser owner = user(PlatformRole.SCHOOL_OWNER, schoolA);
        UUID sessionId = sessionService.open(owner, null, Instant.now().plus(Duration.ofHours(1))).getId();
        String forged = jwtTokenProvider.generateAccessToken(owner.getId(), owner.getEmail(), owner.getUserCode(),
                PlatformRole.PLATFORM_SUPER_ADMIN.name(), null, null, sessionId);
        for (String url : ENDPOINTS) {
            assertThat(status(url, forged)).as(url).isEqualTo(403);
        }
    }

    @Test
    @DisplayName("Another school's analytics: school ids and tenant headers do not open platform data")
    void otherSchoolDenied() throws Exception {
        String ownerOfA = token(user(PlatformRole.SCHOOL_OWNER, schoolA));
        for (String url : ENDPOINTS) {
            MvcResult byParam = mvc.perform(withToken(get(url), ownerOfA)
                    .param("schoolId", schoolB.toString()).param("tenantCode", "school-b")).andReturn();
            assertThat(byParam.getResponse().getStatus()).as(url).isEqualTo(403);
            assertNoData(byParam);

            // The tenant filter rejects a tenant the user does not belong to before any controller runs.
            // (Outside MockMvc the container turns the exception into an error response.)
            try {
                MvcResult byHeader = mvc.perform(withToken(get(url), ownerOfA)
                        .header("X-Tenant-ID", "school-b")).andReturn();
                assertThat(byHeader.getResponse().getStatus()).as(url).isIn(403, 404);
                assertNoData(byHeader);
            } catch (Exception rejected) {
                Throwable cause = rejected instanceof jakarta.servlet.ServletException && rejected.getCause() != null
                        ? rejected.getCause() : rejected;
                assertThat(cause).as(url).isInstanceOfAny(
                        com.vidya.common.exception.TenantNotFoundException.class,
                        com.vidya.common.exception.TenantAccessDeniedException.class);
            }
        }
    }

    @Test
    @DisplayName("A school id parameter does not narrow or change a platform admin's (platform-wide) result")
    void schoolParamHasNoEffectForPlatformAdmin() throws Exception {
        String token = token(user(PlatformRole.PLATFORM_ADMIN, null));
        String plain = body("/api/v1/analytics/onboarding-funnel", token);
        MvcResult withParam = mvc.perform(withToken(get("/api/v1/analytics/onboarding-funnel"), token)
                .param("schoolId", schoolA.toString())).andReturn();
        assertThat(withParam.getResponse().getStatus()).isEqualTo(200);
        assertThat((Object) JsonPath.read(withParam.getResponse().getContentAsString(), "$.data"))
                .isEqualTo(JsonPath.read(plain, "$.data"));
    }

    // ================================================================== database-driven permissions

    @Test
    @DisplayName("Permissions come from the database: a DENY override removes access, GRANT overrides add it")
    void databaseDrivenPermissions() throws Exception {
        PlatformUser admin = user(PlatformRole.PLATFORM_ADMIN, null);
        override(admin, "DASHBOARD_READ", "DENY");
        String adminToken = token(admin);
        for (String url : ENDPOINTS) {
            assertThat(status(url, adminToken)).as("admin with DENY on %s", url).isEqualTo(403);
        }

        PlatformUser staff = user(PlatformRole.PLATFORM_STAFF, null);
        override(staff, "DASHBOARD_READ", "GRANT");
        override(staff, "ONBOARDING_READ", "GRANT");
        String staffToken = token(staff);
        assertThat(status("/api/v1/analytics/onboarding-funnel", staffToken)).isEqualTo(200);
        assertThat(status("/api/v1/analytics/kpis", staffToken)).isEqualTo(403);              // no PAYMENT_READ
        assertThat(status("/api/v1/analytics/revenue-trends", staffToken)).isEqualTo(403);
    }

    @Test
    @DisplayName("A school account granted every analytics permission by override is still denied (scope check)")
    void schoolAccountWithGrantedPermissionsStillDenied() throws Exception {
        PlatformUser owner = user(PlatformRole.SCHOOL_OWNER, schoolA);
        for (String p : List.of("DASHBOARD_READ", "PAYMENT_READ", "SUBSCRIPTION_READ", "ONBOARDING_READ")) {
            override(owner, p, "GRANT");
        }
        assertDeniedEverywhere(token(owner));
    }

    // ================================================================== service level

    @Test
    @DisplayName("The service itself refuses calls without an authenticated platform user (no controller bypass)")
    void serviceLevelEnforced() {
        assertThatThrownBy(() -> analyticsService.getPlatformKpis())
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        assertThatThrownBy(() -> analyticsService.getRevenueTrends(3))
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        assertThatThrownBy(() -> analyticsService.getOnboardingFunnel())
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    }

    @Test
    @DisplayName("Every analytics endpoint and service method carries @PreAuthorize (guards future additions)")
    void everyMethodAnnotated() {
        for (Method m : AnalyticsController.class.getDeclaredMethods()) {
            if (m.isAnnotationPresent(GetMapping.class)) {
                assertThat(m.getAnnotation(PreAuthorize.class)).as("controller %s", m.getName()).isNotNull();
            }
        }
        Arrays.stream(AnalyticsService.class.getDeclaredMethods()).forEach(api -> {
            try {
                Method impl = AnalyticsServiceImpl.class.getMethod(api.getName(), api.getParameterTypes());
                assertThat(impl.getAnnotation(PreAuthorize.class)).as("service %s", api.getName()).isNotNull();
            } catch (NoSuchMethodException e) {
                throw new AssertionError(e);
            }
        });
    }

    // ================================================================== helpers

    private void assertDeniedEverywhere(String token) throws Exception {
        for (String url : ENDPOINTS) {
            MvcResult r = mvc.perform(withToken(get(url), token)).andReturn();
            assertThat(r.getResponse().getStatus()).as(url).isEqualTo(403);
            assertNoData(r);
        }
    }

    private static void assertNoData(MvcResult r) throws Exception {
        String body = r.getResponse().getContentAsString();
        assertThat(body).doesNotContain("totalSchools", "totalSettledRevenue", "monthlyRecurringRevenue",
                "transactionCount", "stageCounts", "channelDistribution");
    }

    private int status(String url, String token) throws Exception {
        return mvc.perform(withToken(get(url), token)).andReturn().getResponse().getStatus();
    }

    private String body(String url, String token) throws Exception {
        MvcResult r = mvc.perform(withToken(get(url), token)).andReturn();
        assertThat(r.getResponse().getStatus()).as(url).isEqualTo(200);
        return r.getResponse().getContentAsString();
    }

    private static MockHttpServletRequestBuilder withToken(MockHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", "Bearer " + token);
    }

    private long count(String sql) {
        Long n = jdbc.queryForObject(sql, Long.class);
        return n == null ? 0 : n;
    }

    private UUID school(String label) {
        UUID id = UUID.randomUUID();
        String code = "ANSEC" + id.toString().substring(0, 8).toUpperCase();
        tx.executeWithoutResult(s -> jdbc.update(
                "INSERT INTO school (id, school_code, school_name, email, status) VALUES (?, ?, ?, ?, 'ACTIVE')",
                id, code, "Analytics Security School " + label, code.toLowerCase() + "@school.test"));
        return id;
    }

    private PlatformUser user(PlatformRole role, UUID schoolId) {
        String id = UUID.randomUUID().toString().substring(0, 8);
        PlatformUser user = new PlatformUser("USR-AN-" + id.toUpperCase(),
                role.name().toLowerCase() + "-" + id + "@analytics.test",
                passwordHash, "Test", role.name(), "+919800000000", role, schoolId);
        return userRepository.save(user);
    }

    /** Adds a GRANT/DENY override for one permission, as the access-control module stores it. */
    private void override(PlatformUser user, String permissionCode, String effect) {
        tx.executeWithoutResult(s -> jdbc.update(
                "INSERT INTO user_permission_override (user_id, permission_id, effect, reason) "
                        + "SELECT ?, id, ?, 'Task 3.2.1 test' FROM access_permission WHERE permission_code = ?",
                user.getId(), effect, permissionCode));
        effectiveAccessService.evict(user.getId());
    }

    private String token(PlatformUser user) {
        // The JWT filter only accepts access tokens bound (via "sid") to an ACTIVE server-side session.
        UUID sessionId = sessionService.open(user, null, Instant.now().plus(Duration.ofHours(1))).getId();
        return jwtTokenProvider.generateAccessToken(user.getId(), user.getEmail(), user.getUserCode(),
                user.getPlatformRole().name(), user.getSchoolId(), null, sessionId);
    }
}
