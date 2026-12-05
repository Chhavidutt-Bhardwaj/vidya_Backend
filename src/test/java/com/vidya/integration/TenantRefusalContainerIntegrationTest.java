package com.vidya.integration;

import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.school.service.SchoolService;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.jwt.JwtTokenProvider;
import com.vidya.security.repository.PlatformUserRepository;
import com.vidya.security.service.PlatformUserDetailsService;
import com.vidya.security.session.service.SessionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L1 in a <b>real servlet container</b> (embedded Tomcat on a random port, plain HTTP client, real
 * PostgreSQL and Redis): how TenantResolutionFilter answers requests for a suspended, deactivated or
 * archived tenant. Unlike MockMvc, an exception escaping a filter here would become the container's
 * generic error, so these tests show what a real client receives.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class TenantRefusalContainerIntegrationTest {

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
        r.add("vidya.security.jwt.secret", () -> "step-3-3-2-container-test-secret-at-least-256-bits-long!!");
    }

    private static final String PASSWORD = "Password@123";
    private static final String BROWSER_ACCEPT = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";

    @LocalServerPort private int port;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private SessionService sessionService;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private PlatformUserRepository userRepository;
    @Autowired private PlatformUserDetailsService userDetailsService;
    @Autowired private SchoolService schoolService;
    @Autowired @Qualifier("masterDataSource") private DataSource masterDataSource;
    @Autowired @Qualifier("masterTransactionManager") private org.springframework.transaction.PlatformTransactionManager masterTx;

    private JdbcTemplate jdbc;
    private org.springframework.transaction.support.TransactionTemplate tx;
    private String passwordHash;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(masterDataSource);
        tx = new org.springframework.transaction.support.TransactionTemplate(masterTx);
        if (passwordHash == null) {
            passwordHash = passwordEncoder.encode(PASSWORD);
        }
    }

    @Test
    @DisplayName("Suspended, deactivated and archived tenants get clean JSON (API) and HTML (web) refusals; "
            + "existing sessions cannot bypass them; reactivation restores access")
    void lifecycleRefusalsOverRealHttp() throws Exception {
        UUID schoolId = school();
        String tenant = tenant(schoolId);
        PlatformUser schoolAdmin = user(PlatformRole.SCHOOL_ADMIN, schoolId);
        PlatformUser superAdmin = user(PlatformRole.PLATFORM_SUPER_ADMIN, null);
        String schoolToken = token(schoolAdmin);
        String adminToken = token(superAdmin);

        // Signed in to the web UI while the school is still active (an existing session).
        HttpClient browser = browser();
        webLogin(browser, schoolAdmin);
        assertThat(get(browser, "/app", null, null).statusCode()).isEqualTo(200);
        assertNotRefused(api("/api/v1/students", schoolToken, tenant));

        // ---- Suspended
        changeStatus(superAdmin, schoolId, SchoolStatus.SUSPENDED, "Unpaid invoices");
        assertJsonRefusal(api("/api/v1/students", schoolToken, tenant), 403, "TENANT_SUSPENDED", tenant);
        assertJsonRefusal(api("/api/v1/students", schoolToken, null), 403, "TENANT_SUSPENDED", tenant); // tenant from the account
        HttpResponse<String> page = get(browser, "/app", null, null);
        assertThat(page.statusCode()).isEqualTo(403);
        assertThat(page.headers().firstValue("Content-Type").orElse("")).startsWith("text/html");
        assertThat(page.body()).contains("Access denied").doesNotContain(tenant).doesNotContain("Exception")
                .doesNotContain("TENANT_SUSPENDED");
        // A non-browser client on the same page (no Accept: text/html) is refused too, without details.
        HttpResponse<String> noAccept = browser.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/app"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(noAccept.statusCode()).isEqualTo(403);
        assertThat(noAccept.body()).doesNotContain(tenant).doesNotContain("Exception").doesNotContain("trace");
        // Platform admins keep managing the school (master-DB API, not tenant-scoped).
        assertThat(api("/api/v1/schools/" + schoolId, adminToken, null).statusCode()).isEqualTo(200);

        // ---- Reactivated: the same sessions work again.
        changeStatus(superAdmin, schoolId, SchoolStatus.ACTIVE, null);
        assertNotRefused(api("/api/v1/students", schoolToken, tenant));
        assertThat(get(browser, "/app", null, null).statusCode()).isEqualTo(200);

        // ---- Deactivated, then archived
        changeStatus(superAdmin, schoolId, SchoolStatus.DEACTIVATED, "Contract ended");
        assertJsonRefusal(api("/api/v1/students", schoolToken, tenant), 403, "TENANT_ACCESS_DENIED", tenant);
        assertThat(get(browser, "/app", null, null).statusCode()).isEqualTo(403);
        changeStatus(superAdmin, schoolId, SchoolStatus.ARCHIVED, null);
        HttpResponse<String> archived = api("/api/v1/students", schoolToken, tenant);
        assertJsonRefusal(archived, 403, "TENANT_ACCESS_DENIED", tenant);
        assertThat(archived.body()).contains("is not active");
        assertThat(get(browser, "/app", null, null).statusCode()).isEqualTo(403);
        assertThat(api("/api/v1/schools/" + schoolId, adminToken, null).statusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("Forged X-Tenant-ID (another school) is 403 and an unknown tenant is 404, both as clean JSON")
    void forgedAndUnknownTenantOverRealHttp() throws Exception {
        UUID mine = school();
        tenant(mine);
        UUID theirs = school();
        String theirTenant = tenant(theirs);
        String token = token(user(PlatformRole.SCHOOL_OWNER, mine));

        HttpResponse<String> forged = api("/api/v1/students", token, theirTenant);
        assertJsonRefusal(forged, 403, "TENANT_ACCESS_DENIED", theirTenant);
        assertThat(forged.body()).contains("do not have access");
        assertJsonRefusal(api("/api/v1/students", token, "t_doesnotexist"), 404, "TENANT_NOT_FOUND", "t_doesnotexist");
    }

    // ------------------------------------------------------------------------------- assertions

    private static void assertJsonRefusal(HttpResponse<String> r, int status, String code, String tenantCode) {
        assertThat(r.statusCode()).as(r.body()).isEqualTo(status);
        assertThat(r.headers().firstValue("Content-Type").orElse("")).startsWith("application/json");
        assertThat(r.body()).contains("\"success\":false", "\"code\":\"" + code + "\"")
                .doesNotContain(tenantCode).doesNotContain("Exception").doesNotContain("trace")
                .doesNotContain("SQL").doesNotContain("REF_P");
    }

    /** The tenant filter let the request through (what happens next, with no tenant database, does not matter). */
    private static void assertNotRefused(HttpResponse<String> r) {
        assertThat(r.body()).doesNotContain("TENANT_SUSPENDED").doesNotContain("TENANT_ACCESS_DENIED")
                .doesNotContain("TENANT_NOT_FOUND");
    }

    // ------------------------------------------------------------------------------- HTTP

    private HttpClient browser() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager())
                .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(10)).build();
    }

    private HttpResponse<String> api(String path, String token, String tenantHeader) throws Exception {
        return get(HttpClient.newHttpClient(), path, token, tenantHeader);
    }

    private HttpResponse<String> get(HttpClient client, String path, String token, String tenantHeader) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET()
                .timeout(Duration.ofSeconds(30));
        if (token != null) {
            b.header("Authorization", "Bearer " + token).header("Accept", "application/json");
        } else {
            b.header("Accept", BROWSER_ACCEPT); // what a real browser sends for a page
        }
        if (tenantHeader != null) {
            b.header("X-Tenant-ID", tenantHeader);
        }
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Real form sign-in: GET /login for the CSRF token and session cookie, then POST the form. */
    private void webLogin(HttpClient browser, PlatformUser user) throws Exception {
        String loginPage = get(browser, "/login", null, null).body();
        Matcher csrf = Pattern.compile("name=\"_csrf\"\\s+value=\"([^\"]+)\"").matcher(loginPage);
        if (!csrf.find()) {
            csrf = Pattern.compile("value=\"([^\"]+)\"\\s+name=\"_csrf\"").matcher(loginPage);
            assertThat(csrf.find()).as("CSRF token on the login page").isTrue();
        }
        String form = "email=" + enc(user.getEmail()) + "&password=" + enc(PASSWORD) + "&_csrf=" + enc(csrf.group(1));
        HttpResponse<String> r = browser.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/login"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).isEqualTo(302);
        assertThat(r.headers().firstValue("Location").orElse("")).endsWith("/app");
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------------------- data

    /** Changes the status through the real service as a signed-in Super Admin (audited, cache evicted). */
    private void changeStatus(PlatformUser admin, UUID schoolId, SchoolStatus status, String reason) {
        var principal = userDetailsService.loadPrincipal(admin.getEmail(), null);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);
        try {
            schoolService.changeSchoolStatus(schoolId, status, reason);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private UUID school() {
        UUID id = UUID.randomUUID();
        String code = "SCH-C" + id.toString().substring(0, 7).toUpperCase();
        tx.executeWithoutResult(st -> jdbc.update(
                "INSERT INTO school (id, school_code, school_name, email, status, board) VALUES (?, ?, ?, ?, 'ACTIVE', 'CBSE')",
                id, code, "Container School " + code, code.toLowerCase() + "@school.test"));
        return id;
    }

    private String tenant(UUID schoolId) {
        String code = "t_" + schoolId.toString().substring(0, 8);
        tx.executeWithoutResult(st -> jdbc.update(
                "INSERT INTO tenant (tenant_code, school_id, status, database_identifier, database_host, database_name, "
                        + "database_username_ref, database_password_ref) VALUES (?, ?, 'ACTIVE', ?, 'localhost', ?, 'REF_U', 'REF_P')",
                code, schoolId, code, "vidya_" + code));
        return code;
    }

    private PlatformUser user(PlatformRole role, UUID schoolId) {
        String id = UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(new PlatformUser("USR-TC-" + id.toUpperCase(),
                role.name().toLowerCase() + "-" + id + "@container.test",
                passwordHash, "Test", role.name(), "+919800000000", role, schoolId));
    }

    private String token(PlatformUser user) {
        UUID sessionId = sessionService.open(user, null, Instant.now().plus(Duration.ofHours(1))).getId();
        return jwtTokenProvider.generateAccessToken(user.getId(), user.getEmail(), user.getUserCode(),
                user.getPlatformRole().name(), user.getSchoolId(), null, sessionId);
    }
}
