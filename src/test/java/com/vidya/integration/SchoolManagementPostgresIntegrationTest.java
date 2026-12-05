package com.vidya.integration;

import com.vidya.security.access.service.EffectiveAccessService;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.jwt.JwtTokenProvider;
import com.vidya.security.repository.PlatformUserRepository;
import com.vidya.security.service.TenantAuthorizationService;
import com.vidya.security.session.service.SessionService;
import com.vidya.tenant.registry.TenantRegistryService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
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
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Step 3.3: School Management end to end against PostgreSQL and Redis containers. Real web sign-in
 * (form login + CSRF), real JWTs bound to server-side sessions, database-resolved permissions, the
 * tenant registry with its Redis cache, method security and the audit log. Nothing about access is mocked.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@Testcontainers
class SchoolManagementPostgresIntegrationTest {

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
        r.add("vidya.security.jwt.secret", () -> "step-3-3-school-management-test-secret-at-least-256-bits!!");
    }

    private static final String PASSWORD = "Password@123";

    @Autowired private WebApplicationContext context;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private SessionService sessionService;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private PlatformUserRepository userRepository;
    @Autowired private EffectiveAccessService effectiveAccessService;
    @Autowired private TenantAuthorizationService tenantAuthorizationService;
    @Autowired private TenantRegistryService tenantRegistryService;
    @Autowired private com.vidya.master.school.service.SchoolService schoolService;
    @Autowired private com.vidya.master.school.service.SchoolDetailService schoolDetailService;
    @Autowired private com.vidya.security.service.PlatformUserDetailsService userDetailsService;
    @Autowired @Qualifier("masterDataSource") private DataSource masterDataSource;
    @Autowired @Qualifier("masterEntityManagerFactory") private EntityManagerFactory masterEmf;
    @Autowired @Qualifier("masterTransactionManager") private PlatformTransactionManager masterTx;

    private MockMvc mvc;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private String passwordHash;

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
    }

    // ================================================================== suspension end to end

    @Test
    @DisplayName("Suspend via the web page: school + tenant change together, school users are blocked, "
            + "reactivation restores access, both changes are audited with the real actor")
    void suspendAndReactivate() throws Exception {
        School s = school("ACTIVE");
        String tenantCode = tenant(s.id(), "ACTIVE");
        PlatformUser admin = user(PlatformRole.PLATFORM_SUPER_ADMIN, null);
        PlatformUser schoolAdmin = user(PlatformRole.SCHOOL_ADMIN, s.id());
        String schoolToken = token(schoolAdmin);

        // Before: the school user can reach its tenant and its school's records.
        assertThat(tenantRegistryService.findByTenantCode(tenantCode)).get()
                .extracting(r -> r.status()).isEqualTo("ACTIVE"); // also warms the Redis cache
        assertThat(tenantAuthorizationService.canAccessTenant(schoolAdmin.getId(), tenantCode)).isTrue();
        assertThat(apiStatus(get("/api/v1/schools/" + s.id() + "/contacts"), schoolToken)).isEqualTo(200);

        MockHttpSession web = webLogin(admin);
        String forgedActor = UUID.randomUUID().toString();
        mvc.perform(post("/app/schools/" + s.code() + "/status").session(web).with(csrf())
                        .param("status", "SUSPENDED").param("reason", "Unpaid invoices")
                        .param("userId", forgedActor).header("X-User-Id", forgedActor))
                .andExpect(r -> assertThat(r.getResponse().getStatus()).isEqualTo(302));

        assertThat(value("SELECT status FROM school WHERE id = ?", s.id())).isEqualTo("SUSPENDED");
        assertThat(value("SELECT status FROM tenant WHERE school_id = ?", s.id())).isEqualTo("SUSPENDED");
        assertThat(value("SELECT CAST(suspended_at IS NOT NULL AS varchar) FROM tenant WHERE school_id = ?", s.id())).isEqualTo("true");

        // After commit the cached registry entry was evicted: the new status is seen at once.
        assertThat(tenantRegistryService.findByTenantCode(tenantCode)).get()
                .extracting(r -> r.status()).isEqualTo("SUSPENDED");
        assertThat(tenantAuthorizationService.canAccessTenant(schoolAdmin.getId(), tenantCode)).isFalse();
        assertThat(apiStatus(get("/api/v1/schools/" + s.id() + "/contacts"), schoolToken)).isEqualTo(403);
        // Platform admins can still manage the suspended school.
        assertThat(mvc.perform(get("/app/schools/" + s.code()).session(web)).andReturn().getResponse().getStatus())
                .isEqualTo(200);

        Map<String, Object> audit = jdbc.queryForMap("SELECT CAST(performed_by AS varchar) AS actor, performed_by_type, "
                + "CAST(old_value AS varchar) AS old_value, CAST(new_value AS varchar) AS new_value FROM audit_log "
                + "WHERE entity_type = 'SCHOOL' AND entity_id = ? AND action = 'STATUS_CHANGE'", s.id());
        assertThat(audit.get("actor")).isEqualTo(admin.getId().toString()).isNotEqualTo(forgedActor);
        assertThat(audit.get("performed_by_type")).isEqualTo("PLATFORM_USER");
        assertThat((String) audit.get("old_value")).contains("ACTIVE");
        assertThat((String) audit.get("new_value")).contains("SUSPENDED", "Unpaid invoices", s.code())
                .doesNotContain("password").doesNotContain(PASSWORD);

        // Reactivate.
        mvc.perform(post("/app/schools/" + s.code() + "/status").session(web).with(csrf()).param("status", "ACTIVE"))
                .andExpect(r -> assertThat(r.getResponse().getStatus()).isEqualTo(302));
        assertThat(value("SELECT status FROM school WHERE id = ?", s.id())).isEqualTo("ACTIVE");
        assertThat(value("SELECT status FROM tenant WHERE school_id = ?", s.id())).isEqualTo("ACTIVE");
        assertThat(value("SELECT CAST(suspended_at IS NULL AS varchar) FROM tenant WHERE school_id = ?", s.id())).isEqualTo("true");
        assertThat(tenantAuthorizationService.canAccessTenant(schoolAdmin.getId(), tenantCode)).isTrue();
        assertThat(apiStatus(get("/api/v1/schools/" + s.id() + "/contacts"), schoolToken)).isEqualTo(200);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_id = '" + s.id() + "' AND action = 'STATUS_CHANGE'"))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("Refused transitions change nothing (API returns 422, school and tenant untouched, no audit)")
    void refusedTransition() throws Exception {
        School s = school("DRAFT");
        tenant(s.id(), "PROVISIONED");
        String token = token(user(PlatformRole.PLATFORM_SUPER_ADMIN, null));

        assertThat(apiStatus(patch("/api/v1/schools/" + s.id() + "/status").param("status", "ACTIVE"), token)).isEqualTo(422);
        School archived = school("ACTIVE");
        assertThat(apiStatus(patch("/api/v1/schools/" + archived.id() + "/status").param("status", "ARCHIVED"), token)).isEqualTo(422);

        assertThat(value("SELECT status FROM school WHERE id = ?", s.id())).isEqualTo("DRAFT");
        assertThat(value("SELECT status FROM tenant WHERE school_id = ?", s.id())).isEqualTo("PROVISIONED");
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_id IN ('" + s.id() + "','" + archived.id() + "')")).isZero();
    }

    @Test
    @DisplayName("Platform Admin without TENANT_SUSPEND cannot change status (API and web)")
    void statusNeedsTenantSuspend() throws Exception {
        School s = school("ACTIVE");
        PlatformUser admin = user(PlatformRole.PLATFORM_ADMIN, null);
        override(admin, "TENANT_SUSPEND", "DENY");

        assertThat(apiStatus(patch("/api/v1/schools/" + s.id() + "/status").param("status", "SUSPENDED"), token(admin)))
                .isEqualTo(403);
        MockHttpSession web = webLogin(admin);
        assertThat(mvc.perform(post("/app/schools/" + s.code() + "/status").session(web).with(csrf())
                .param("status", "SUSPENDED").param("reason", "x")).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(value("SELECT status FROM school WHERE id = ?", s.id())).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("Deactivation and archival: school users stay blocked at every layer; platform admins keep read access")
    void deactivateThenArchive() throws Exception {
        School s = school("ACTIVE");
        String tenantCode = tenant(s.id(), "ACTIVE");
        PlatformUser admin = user(PlatformRole.PLATFORM_SUPER_ADMIN, null);
        PlatformUser owner = user(PlatformRole.SCHOOL_OWNER, s.id());
        String ownerToken = token(owner);
        assertThat(apiStatus(get("/api/v1/schools/" + s.id() + "/contacts"), ownerToken)).isEqualTo(200);

        MockHttpSession web = webLogin(admin);
        mvc.perform(post("/app/schools/" + s.code() + "/status").session(web).with(csrf())
                .param("status", "DEACTIVATED").param("reason", "Contract ended"));
        assertThat(value("SELECT status FROM school WHERE id = ?", s.id())).isEqualTo("DEACTIVATED");
        assertThat(value("SELECT status FROM tenant WHERE school_id = ?", s.id())).isEqualTo("DEACTIVATED");
        assertThat(tenantAuthorizationService.canAccessTenant(owner.getId(), tenantCode)).isFalse();
        assertThat(apiStatus(get("/api/v1/schools/" + s.id() + "/contacts"), ownerToken)).isEqualTo(403);
        assertThat(tenantFilterOutcome(ownerToken, tenantCode)).isEqualTo("TENANT_INACTIVE");

        // A deactivated school cannot be reactivated from here.
        mvc.perform(post("/app/schools/" + s.code() + "/status").session(web).with(csrf()).param("status", "ACTIVE"));
        assertThat(value("SELECT status FROM school WHERE id = ?", s.id())).isEqualTo("DEACTIVATED");

        mvc.perform(post("/app/schools/" + s.code() + "/status").session(web).with(csrf()).param("status", "ARCHIVED"));
        assertThat(value("SELECT status FROM school WHERE id = ?", s.id())).isEqualTo("ARCHIVED");
        assertThat(value("SELECT status FROM tenant WHERE school_id = ?", s.id())).isEqualTo("ARCHIVED");
        assertThat(apiStatus(get("/api/v1/schools/" + s.id() + "/contacts"), ownerToken)).isEqualTo(403);
        // Platform admins can still open the record.
        assertThat(mvc.perform(get("/app/schools/" + s.code()).session(web)).andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_id = '" + s.id() + "' AND action = 'STATUS_CHANGE'"))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("Sessions opened before the suspension cannot bypass it (JWT and tenant header, both re-checked per request)")
    void existingSessionsCannotBypassSuspension() throws Exception {
        School s = school("ACTIVE");
        String tenantCode = tenant(s.id(), "ACTIVE");
        PlatformUser teacher = user(PlatformRole.PRINCIPAL, s.id());
        String tokenBefore = token(teacher);
        assertThat(tenantFilterOutcome(tokenBefore, tenantCode)).isEqualTo("passed");

        MockHttpSession web = webLogin(user(PlatformRole.PLATFORM_SUPER_ADMIN, null));
        mvc.perform(post("/app/schools/" + s.code() + "/status").session(web).with(csrf())
                .param("status", "SUSPENDED").param("reason", "Audit"));

        assertThat(tenantFilterOutcome(tokenBefore, tenantCode)).isEqualTo("TENANT_SUSPENDED");
        assertThat(apiStatus(get("/api/v1/schools/" + s.id() + "/contacts"), tokenBefore)).isEqualTo(403);
    }

    @Test
    @DisplayName("A school user cannot reach another school's tenant by forging X-Tenant-ID")
    void forgedTenantHeader() throws Exception {
        School mine = school("ACTIVE");
        tenant(mine.id(), "ACTIVE");
        School theirs = school("ACTIVE");
        String theirTenant = tenant(theirs.id(), "ACTIVE");
        String token = token(user(PlatformRole.SCHOOL_ADMIN, mine.id()));
        assertThat(tenantFilterOutcome(token, theirTenant)).isEqualTo("TENANT_ACCESS_DENIED");
    }

    @Test
    @DisplayName("If the audit write fails, the status change rolls back completely (school and tenant unchanged)")
    void failedAuditRollsBackStatusChange() throws Exception {
        School s = school("ACTIVE");
        tenant(s.id(), "ACTIVE");
        MockHttpSession web = webLogin(user(PlatformRole.PLATFORM_SUPER_ADMIN, null));
        String fn = "fail_audit_" + s.id().toString().substring(0, 8);
        tx.executeWithoutResult(st -> {
            jdbc.execute("CREATE FUNCTION " + fn + "() RETURNS trigger AS $$ BEGIN "
                    + "IF NEW.entity_id = '" + s.id() + "' THEN RAISE EXCEPTION 'audit unavailable'; END IF; "
                    + "RETURN NEW; END $$ LANGUAGE plpgsql");
            jdbc.execute("CREATE TRIGGER " + fn + " BEFORE INSERT ON audit_log FOR EACH ROW EXECUTE FUNCTION " + fn + "()");
        });
        try {
            MvcResult r = mvc.perform(post("/app/schools/" + s.code() + "/status").session(web).with(csrf())
                    .param("status", "SUSPENDED").param("reason", "x")).andReturn();
            assertThat(r.getResponse().getStatus()).isEqualTo(500);
            String html = r.getResponse().getContentAsString();
            assertThat(html).doesNotContain("audit unavailable").doesNotContain("SQL").doesNotContain("Exception");
        } finally {
            tx.executeWithoutResult(st -> {
                jdbc.execute("DROP TRIGGER " + fn + " ON audit_log");
                jdbc.execute("DROP FUNCTION " + fn + "()");
            });
        }
        assertThat(value("SELECT status FROM school WHERE id = ?", s.id())).isEqualTo("ACTIVE");
        assertThat(value("SELECT status FROM tenant WHERE school_id = ?", s.id())).isEqualTo("ACTIVE");
        assertThat(value("SELECT CAST(suspended_at IS NULL AS varchar) FROM tenant WHERE school_id = ?", s.id())).isEqualTo("true");
    }

    @Test
    @DisplayName("Profile edits, branches, contacts, addresses and boards persist through the web forms and are audited")
    void profileEditingPersists() throws Exception {
        School s = school("ACTIVE");
        PlatformUser admin = user(PlatformRole.PLATFORM_SUPER_ADMIN, null);
        MockHttpSession web = webLogin(admin);
        String base = "/app/schools/" + s.code();

        assertThat(mvc.perform(post(base + "/edit").session(web).with(csrf()).param("schoolName", "Renamed <School>")
                .param("email", "renamed@school.test").param("board", "ICSE").param("schoolType", "SECONDARY")
                .param("website", "https://renamed.test")).andReturn().getResponse().getRedirectedUrl()).isEqualTo(base);
        assertThat(value("SELECT school_name FROM school WHERE id = ?", s.id())).isEqualTo("Renamed <School>");
        assertThat(value("SELECT board FROM school WHERE id = ?", s.id())).isEqualTo("ICSE");
        String detail = mvc.perform(get(base).session(web)).andReturn().getResponse().getContentAsString();
        assertThat(detail).contains("Renamed &lt;School&gt;").doesNotContain("Renamed <School>");

        mvc.perform(post(base + "/branches").session(web).with(csrf()).param("branchName", "North Campus")
                .param("mainBranch", "true").param("city", "Pune"));
        String branchCode = value("SELECT branch_code FROM school_branch WHERE school_id = ? AND branch_name = 'North Campus'", s.id());
        mvc.perform(post(base + "/branches").session(web).with(csrf()).param("branchName", "South Campus"));
        String south = value("SELECT branch_code FROM school_branch WHERE school_id = ? AND branch_name = 'South Campus'", s.id());
        mvc.perform(post(base + "/branches/" + south + "/status").session(web).with(csrf()).param("status", "INACTIVE"));
        assertThat(value("SELECT status FROM school_branch WHERE branch_code = ?", south)).isEqualTo("INACTIVE");
        mvc.perform(post(base + "/branches/" + south + "/status").session(web).with(csrf()).param("status", "ACTIVE"));
        assertThat(value("SELECT status FROM school_branch WHERE branch_code = ?", south)).isEqualTo("ACTIVE");
        mvc.perform(post(base + "/branches/" + branchCode).session(web).with(csrf()).param("branchName", "North Campus 2")
                .param("mainBranch", "true"));
        assertThat(value("SELECT branch_name FROM school_branch WHERE branch_code = ?", branchCode)).isEqualTo("North Campus 2");

        mvc.perform(post(base + "/contacts").session(web).with(csrf()).param("contactType", "PRINCIPAL")
                .param("fullName", "Asha Rao").param("email", "asha@school.test").param("phone", "+919800000001")
                .param("branchCode", branchCode));
        assertThat(value("SELECT CAST(branch_id IS NOT NULL AS varchar) FROM school_contact_detail WHERE school_id = ?", s.id())).isEqualTo("true");
        String contactId = value("SELECT CAST(id AS varchar) FROM school_contact_detail WHERE school_id = ?", s.id());
        mvc.perform(post(base + "/contacts/" + contactId + "/delete").session(web).with(csrf()));
        assertThat(count("SELECT COUNT(*) FROM school_contact_detail WHERE school_id = '" + s.id() + "'")).isZero();

        mvc.perform(post(base + "/addresses").session(web).with(csrf()).param("addressType", "CAMPUS_PRIMARY")
                .param("addressLine1", "1 Main Rd").param("city", "Pune").param("state", "MH").param("pincode", "411001"));
        assertThat(count("SELECT COUNT(*) FROM school_address WHERE school_id = '" + s.id() + "'")).isEqualTo(1);

        mvc.perform(post(base + "/boards").session(web).with(csrf()).param("boardType", "CBSE")
                .param("affiliationNumber", "AFF-77").param("validFrom", "2026-01-01").param("validTo", "2025-01-01"));
        assertThat(count("SELECT COUNT(*) FROM school_board_affiliation WHERE school_id = '" + s.id() + "'"))
                .as("invalid date range is refused").isZero();
        mvc.perform(post(base + "/boards").session(web).with(csrf()).param("boardType", "CBSE")
                .param("affiliationNumber", "AFF-77").param("validFrom", "2026-01-01").param("validTo", "2031-01-01")
                .param("affiliationLetterUrl", "https://cbse.test/aff77.pdf"));
        assertThat(count("SELECT COUNT(*) FROM school_board_affiliation WHERE school_id = '" + s.id() + "'")).isEqualTo(1);

        assertThat(jdbc.queryForList("SELECT entity_type || ':' || action FROM audit_log WHERE performed_by = ? AND entity_type LIKE 'SCHOOL%' ORDER BY created_at",
                String.class, admin.getId()))
                .as("school, 2 branches, 3 branch updates, contact add+delete, address, board").hasSize(10);
    }

    @Test
    @DisplayName("Document rejection persists the reason and reviewer, and is audited")
    void rejectDocumentPersists() throws Exception {
        School s = school("ACTIVE");
        UUID doc = document(s.id(), "https://files.vidya.test/noc.pdf");
        PlatformUser admin = user(PlatformRole.PLATFORM_SUPER_ADMIN, null);
        MockHttpSession web = webLogin(admin);
        mvc.perform(post("/app/schools/" + s.code() + "/documents/" + doc + "/reject").session(web).with(csrf())
                .param("reason", "Expired certificate"));
        assertThat(value("SELECT verification_status FROM school_document WHERE id = ?", doc)).isEqualTo("REJECTED");
        assertThat(value("SELECT rejection_reason FROM school_document WHERE id = ?", doc)).isEqualTo("Expired certificate");
        assertThat(value("SELECT CAST(performed_by AS varchar) FROM audit_log WHERE entity_id = ?", doc)).isEqualTo(admin.getId().toString());
    }

    /**
     * Runs a tenant-scoped API request and reports what the tenant filter did: the refusal code it
     * answered with, or "passed". A refusal is recognised by status + code + the filter's own fixed
     * message, so an error raised further down the chain can never be mistaken for a filter decision.
     */
    private String tenantFilterOutcome(String token, String tenantCode) throws Exception {
        MvcResult r;
        try {
            // A tenant-scoped path (not exempt from TenantResolutionFilter). The test tenant has no real
            // database, so anything after the filter may fail: that still means the filter let it through.
            r = mvc.perform(get("/api/v1/students").header("Authorization", "Bearer " + token)
                    .header("X-Tenant-ID", tenantCode)).andReturn();
        } catch (Exception afterTheFilter) {
            return "passed";
        }
        int status = r.getResponse().getStatus();
        String body = r.getResponse().getContentAsString();
        if (status == 403 && body.contains("\"code\":\"TENANT_SUSPENDED\"") && body.contains("currently suspended")) {
            return "TENANT_SUSPENDED";
        }
        if (status == 403 && body.contains("\"code\":\"TENANT_ACCESS_DENIED\"") && body.contains("is not active")) {
            return "TENANT_INACTIVE";
        }
        if (status == 403 && body.contains("\"code\":\"TENANT_ACCESS_DENIED\"") && body.contains("do not have access")) {
            return "TENANT_ACCESS_DENIED";
        }
        if (status == 404 && body.contains("\"code\":\"TENANT_NOT_FOUND\"") && body.contains("could not be found")) {
            return "TENANT_NOT_FOUND";
        }
        return "passed";
    }

    // ================================================================== web access matrix

    @Test
    @DisplayName("Web access: Super Admin and Platform Admin allowed; staff, school owner and principal denied")
    void webAccessMatrix() throws Exception {
        School s = school("ACTIVE");
        assertThat(webStatus(user(PlatformRole.PLATFORM_SUPER_ADMIN, null), "/app/schools")).isEqualTo(200);
        assertThat(webStatus(user(PlatformRole.PLATFORM_ADMIN, null), "/app/schools/" + s.code())).isEqualTo(200);
        assertThat(webStatus(user(PlatformRole.PLATFORM_STAFF, null), "/app/schools")).isEqualTo(403);
        assertThat(webStatus(user(PlatformRole.SCHOOL_OWNER, s.id()), "/app/schools")).isEqualTo(403);
        assertThat(webStatus(user(PlatformRole.PRINCIPAL, s.id()), "/app/schools/" + s.code())).isEqualTo(403);
    }

    @Test
    @DisplayName("CSRF: a state change without the token is refused and changes nothing")
    void csrfRequired() throws Exception {
        School s = school("ACTIVE");
        MockHttpSession web = webLogin(user(PlatformRole.PLATFORM_SUPER_ADMIN, null));
        MvcResult r = mvc.perform(post("/app/schools/" + s.code() + "/status").session(web)
                .param("status", "SUSPENDED").param("reason", "x")).andReturn();
        assertThat(r.getResponse().getRedirectedUrl()).isEqualTo("/login?expired");
        assertThat(value("SELECT status FROM school WHERE id = ?", s.id())).isEqualTo("ACTIVE");
    }

    // ================================================================== cross-school (IDOR)

    @Test
    @DisplayName("A school owner cannot change another school's contact through their own school's URL")
    void crossSchoolContactRefused() throws Exception {
        School mine = school("ACTIVE");
        School theirs = school("ACTIVE");
        UUID theirContact = contact(theirs.id(), "Original Name");
        String ownerToken = token(user(PlatformRole.SCHOOL_OWNER, mine.id()));
        String body = "{\"contactType\":\"PRINCIPAL\",\"fullName\":\"Hijacked\",\"email\":\"x@y.in\",\"phone\":\"+911234567890\",\"isPrimary\":false}";

        assertThat(apiStatus(put("/api/v1/schools/" + mine.id() + "/contacts/" + theirContact)
                .contentType(MediaType.APPLICATION_JSON).content(body), ownerToken)).isEqualTo(404);
        assertThat(apiStatus(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/v1/schools/" + mine.id() + "/contacts/" + theirContact), ownerToken)).isEqualTo(404);
        // And directly against the other school: denied by school scope.
        assertThat(apiStatus(put("/api/v1/schools/" + theirs.id() + "/contacts/" + theirContact)
                .contentType(MediaType.APPLICATION_JSON).content(body), ownerToken)).isEqualTo(403);

        assertThat(value("SELECT full_name FROM school_contact_detail WHERE id = ?", theirContact)).isEqualTo("Original Name");
    }

    // ================================================================== documents

    @Test
    @DisplayName("Verification is attributed to the signed-in user even when a verifier id is forged")
    void verifierFromPrincipal() throws Exception {
        School s = school("ACTIVE");
        UUID doc = document(s.id(), "https://files.vidya.test/noc.pdf");
        PlatformUser admin = user(PlatformRole.PLATFORM_SUPER_ADMIN, null);
        UUID forged = user(PlatformRole.PLATFORM_ADMIN, null).getId();

        assertThat(apiStatus(post("/api/v1/schools/" + s.id() + "/documents/" + doc + "/verify")
                .param("verifiedByUserId", forged.toString()), token(admin))).isEqualTo(200);

        assertThat(value("SELECT CAST(verified_by_user_id AS varchar) FROM school_document WHERE id = ?", doc))
                .isEqualTo(admin.getId().toString());
        assertThat(value("SELECT CAST(performed_by AS varchar) FROM audit_log WHERE entity_id = ? AND entity_type = 'SCHOOL_DOCUMENT'", doc))
                .isEqualTo(admin.getId().toString());

        // Verifying again is a refused state change.
        assertThat(apiStatus(post("/api/v1/schools/" + s.id() + "/documents/" + doc + "/verify"), token(admin))).isEqualTo(422);
    }

    @Test
    @DisplayName("javascript: document URLs are rejected by the API and never rendered as links")
    void unsafeDocumentUrl() throws Exception {
        School s = school("ACTIVE");
        String token = token(user(PlatformRole.PLATFORM_SUPER_ADMIN, null));
        String body = "{\"documentType\":\"%s\",\"documentName\":\"NOC\",\"fileUrl\":\"javascript:alert(1)\"}"
                .formatted(com.vidya.master.school.entity.SchoolDocumentType.values()[0].name());
        assertThat(apiStatus(post("/api/v1/schools/" + s.id() + "/documents")
                .contentType(MediaType.APPLICATION_JSON).content(body), token)).isEqualTo(400);

        // A legacy row stored before validation existed is shown as text only.
        document(s.id(), "javascript:alert(document.cookie)");
        MockHttpSession web = webLogin(user(PlatformRole.PLATFORM_SUPER_ADMIN, null));
        String html = mvc.perform(get("/app/schools/" + s.code()).param("tab", "documents").session(web))
                .andReturn().getResponse().getContentAsString();
        assertThat(html).doesNotContain("href=\"javascript:").contains("data-unsafe-link");
    }

    // ================================================================== relationship endpoints

    @Test
    @DisplayName("Relationship endpoints are no longer open to every signed-in user")
    void relationshipEndpointsGuarded() throws Exception {
        School mine = school("ACTIVE");
        School theirs = school("ACTIVE");
        String staff = token(user(PlatformRole.PLATFORM_STAFF, null));
        String owner = token(user(PlatformRole.SCHOOL_OWNER, mine.id()));

        assertThat(apiStatus(post("/api/v1/schools/" + mine.id() + "/relationship/auto-assign-nearest"), staff)).isEqualTo(403);
        assertThat(apiStatus(post("/api/v1/schools/" + mine.id() + "/relationship/auto-assign-nearest"), owner)).isEqualTo(403);
        assertThat(apiStatus(get("/api/v1/schools/" + theirs.id() + "/relationship"), owner)).isEqualTo(403);
        assertThat(apiStatus(get("/api/v1/hubs/" + UUID.randomUUID() + "/assigned-schools"), owner)).isEqualTo(403);
        assertThat(apiStatus(get("/api/v1/schools/" + mine.id() + "/relationship"), owner)).isEqualTo(200);
    }

    // ================================================================== performance

    @Test
    @DisplayName("The school list runs the same number of SQL statements for a page of 10 or 50 schools (no N+1)")
    void listStatementCountIsConstant() throws Exception {
        MockHttpSession web = webLogin(user(PlatformRole.PLATFORM_SUPER_ADMIN, null));
        Statistics stats = masterEmf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            // Both pages are full, so both runs include the total-count query.
            for (int i = 0; i < 11; i++) {
                School s = school("ACTIVE");
                branch(s.id(), true);
            }
            long small = statementsForList(stats, web, 10);
            for (int i = 0; i < 45; i++) {
                School s = school("ACTIVE");
                branch(s.id(), true);
                branch(s.id(), false);
            }
            long large = statementsForList(stats, web, 50);
            assertThat(large).as("statements for 50 rows vs 10 rows").isEqualTo(small);
        } finally {
            stats.setStatisticsEnabled(false);
        }
    }

    private long statementsForList(Statistics stats, MockHttpSession web, int size) throws Exception {
        stats.clear();
        MvcResult r = mvc.perform(get("/app/schools").param("size", String.valueOf(size)).session(web)).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(r.getResponse().getContentAsString().split("data-school=\"", -1).length - 1).isEqualTo(size);
        return stats.getPrepareStatementCount();
    }

    // ================================================================== helpers

    // ================================================================== M1: service-level authorization
    // The services are called directly (no controller), as a future module or job would, with
    // principals loaded from the database exactly as the JWT and web-session filters load them.

    @Test
    @DisplayName("M1: direct service calls without a signed-in user are refused and change nothing")
    void serviceCallsNeedAuthentication() {
        School s = school("ACTIVE");
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> schoolService.getAllSchools(org.springframework.data.domain.PageRequest.of(0, 5), null, null, null))
                .isInstanceOf(org.springframework.security.authentication.AuthenticationCredentialsNotFoundException.class);
        assertThatThrownBy(() -> schoolService.changeSchoolStatus(s.id(), com.vidya.master.school.entity.SchoolStatus.SUSPENDED, "x"))
                .isInstanceOf(org.springframework.security.authentication.AuthenticationCredentialsNotFoundException.class);
        assertThatThrownBy(() -> schoolDetailService.getContacts(s.id()))
                .isInstanceOf(org.springframework.security.authentication.AuthenticationCredentialsNotFoundException.class);
        assertThat(value("SELECT status FROM school WHERE id = ?", s.id())).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("M1: Super Admin and Platform Admin act per their database permissions; DENY overrides apply; staff refused")
    void serviceCallsPlatformAccounts() {
        School s = school("ACTIVE");
        tenant(s.id(), "ACTIVE");
        PlatformUser superAdmin = user(PlatformRole.PLATFORM_SUPER_ADMIN, null);
        PlatformUser admin = user(PlatformRole.PLATFORM_ADMIN, null);
        PlatformUser staff = user(PlatformRole.PLATFORM_STAFF, null);
        var page = org.springframework.data.domain.PageRequest.of(0, 5);

        assertThat(as(superAdmin, () -> schoolService.getAllSchools(page, null, null, null))).isNotNull();
        assertThat(as(admin, () -> schoolService.countSchoolsByStatus())).isNotEmpty();
        assertThat(as(admin, () -> schoolDetailService.getCompleteSchoolProfile(s.id()))).isNotNull();
        as(superAdmin, () -> schoolService.changeSchoolStatus(s.id(), com.vidya.master.school.entity.SchoolStatus.SUSPENDED, "Audit"));
        assertThat(value("SELECT status FROM school WHERE id = ?", s.id())).isEqualTo("SUSPENDED");
        as(admin, () -> schoolService.changeSchoolStatus(s.id(), com.vidya.master.school.entity.SchoolStatus.ACTIVE, null));
        assertThat(value("SELECT status FROM school WHERE id = ?", s.id())).isEqualTo("ACTIVE");

        // DENY overrides are honoured at the service, not only at the controller.
        override(admin, "TENANT_SUSPEND", "DENY");
        assertThatThrownBy(() -> as(admin, () -> schoolService.changeSchoolStatus(s.id(),
                com.vidya.master.school.entity.SchoolStatus.SUSPENDED, "x")))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThat(value("SELECT status FROM school WHERE id = ?", s.id())).isEqualTo("ACTIVE");
        PlatformUser readDenied = user(PlatformRole.PLATFORM_ADMIN, null);
        override(readDenied, "SCHOOL_READ", "DENY");
        assertThatThrownBy(() -> as(readDenied, () -> schoolService.getAllSchools(page, null, null, null)))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);

        // Platform staff hold no school permissions.
        assertThatThrownBy(() -> as(staff, () -> schoolService.getAllSchools(page, null, null, null)))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThatThrownBy(() -> as(staff, () -> schoolService.changeSchoolStatus(s.id(),
                com.vidya.master.school.entity.SchoolStatus.SUSPENDED, "x")))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThat(value("SELECT status FROM school WHERE id = ?", s.id())).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("M1: school owner and principal reach only their own active school, never platform-wide operations")
    void serviceCallsSchoolAccounts() {
        School mine = school("ACTIVE");
        School theirs = school("ACTIVE");
        UUID theirDoc = document(theirs.id(), "https://files.vidya.test/a.pdf");
        UUID myDoc = document(mine.id(), "https://files.vidya.test/b.pdf");
        branch(theirs.id(), true);
        PlatformUser owner = user(PlatformRole.SCHOOL_OWNER, mine.id());
        PlatformUser principal = user(PlatformRole.PRINCIPAL, mine.id());
        var page = org.springframework.data.domain.PageRequest.of(0, 5);
        var contact = new com.vidya.master.school.dto.SchoolContactRequest(null,
                com.vidya.master.school.entity.SchoolContactType.PRINCIPAL, "Hijacked", null, "x@y.in", "+911234567890", null, false);

        for (PlatformUser u : java.util.List.of(owner, principal)) {
            String who = u.getPlatformRole().name();
            // Own school: allowed (by id and by code).
            assertThat(as(u, () -> schoolService.getSchoolById(mine.id())).schoolCode()).as(who).isEqualTo(mine.code());
            assertThat(as(u, () -> schoolService.getSchoolByCode(mine.code())).id()).as(who).isEqualTo(mine.id());
            assertThat(as(u, () -> schoolDetailService.getContacts(mine.id()))).as(who).isNotNull();
            // Another school, by id, by code, or through a child record: refused.
            for (Runnable call : java.util.List.<Runnable>of(
                    () -> schoolService.getSchoolById(theirs.id()),
                    () -> schoolService.getSchoolByCode(theirs.code()),
                    () -> schoolService.getSchoolBranches(theirs.id(), page),
                    () -> schoolService.findBranchByCode(theirs.id(), "ANY"),
                    () -> schoolDetailService.getDocuments(theirs.id()),
                    () -> schoolDetailService.addContact(theirs.id(), contact),
                    // Platform-wide or platform-only operations: refused even for the own school.
                    () -> schoolService.getAllSchools(page, null, null, null),
                    () -> schoolService.countSchoolsByStatus(),
                    () -> schoolService.getMasterStats(),
                    () -> schoolService.findTenantSummary(mine.id()),
                    () -> schoolService.changeSchoolStatus(mine.id(), com.vidya.master.school.entity.SchoolStatus.SUSPENDED, "x"),
                    () -> schoolDetailService.verifyDocument(mine.id(), myDoc, u.getId()),
                    () -> schoolDetailService.rejectDocument(theirs.id(), theirDoc, u.getId(), "no"))) {
                assertThatThrownBy(() -> asDo(u, call)).as(who).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            }
        }
        assertThat(count("SELECT COUNT(*) FROM school_contact_detail WHERE school_id = '" + theirs.id() + "'")).isZero();
        assertThat(value("SELECT status FROM school WHERE id = ?", mine.id())).isEqualTo("ACTIVE");
        assertThat(value("SELECT verification_status FROM school_document WHERE id = ?", myDoc)).isEqualTo("PENDING");
        assertThat(value("SELECT verification_status FROM school_document WHERE id = ?", theirDoc)).isEqualTo("PENDING");

        // A suspended school is closed to its own users at the service too.
        tx.executeWithoutResult(st -> jdbc.update("UPDATE school SET status = 'SUSPENDED' WHERE id = ?", mine.id()));
        assertThatThrownBy(() -> as(owner, () -> schoolService.getSchoolById(mine.id())))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Test
    @DisplayName("M1: forged authorities in the security context cannot make a school account platform-wide or cross-school")
    void forgedAuthoritiesDoNotElevate() {
        School mine = school("ACTIVE");
        School theirs = school("ACTIVE");
        PlatformUser owner = user(PlatformRole.SCHOOL_OWNER, mine.id());
        var realPrincipal = userDetailsService.loadPrincipal(owner.getEmail(), null);
        var forged = java.util.List.of(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_PLATFORM_SUPER_ADMIN"),
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCHOOL_READ"),
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCHOOL_UPDATE"),
                new org.springframework.security.core.authority.SimpleGrantedAuthority("TENANT_SUSPEND"),
                new org.springframework.security.core.authority.SimpleGrantedAuthority("ONBOARDING_VERIFY"));
        var context = org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
        context.setAuthentication(org.springframework.security.authentication.UsernamePasswordAuthenticationToken
                .authenticated(realPrincipal, null, forged));
        org.springframework.security.core.context.SecurityContextHolder.setContext(context);
        try {
            // Scope and school membership come from the database, not from the granted authorities.
            assertThatThrownBy(() -> schoolService.getAllSchools(org.springframework.data.domain.PageRequest.of(0, 5), null, null, null))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> schoolService.changeSchoolStatus(theirs.id(), com.vidya.master.school.entity.SchoolStatus.SUSPENDED, "x"))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> schoolDetailService.getContacts(theirs.id()))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        assertThat(value("SELECT status FROM school WHERE id = ?", theirs.id())).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("M1: a direct caller cannot record someone else as the document reviewer")
    void reviewerMustBeAuthenticatedUser() {
        School s = school("ACTIVE");
        UUID doc = document(s.id(), "https://files.vidya.test/noc.pdf");
        PlatformUser admin = user(PlatformRole.PLATFORM_SUPER_ADMIN, null);
        UUID someoneElse = user(PlatformRole.PLATFORM_ADMIN, null).getId();

        assertThatThrownBy(() -> as(admin, () -> schoolDetailService.verifyDocument(s.id(), doc, someoneElse)))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThat(value("SELECT verification_status FROM school_document WHERE id = ?", doc)).isEqualTo("PENDING");

        as(admin, () -> schoolDetailService.verifyDocument(s.id(), doc, admin.getId()));
        assertThat(value("SELECT verification_status FROM school_document WHERE id = ?", doc)).isEqualTo("VERIFIED");
        assertThat(value("SELECT CAST(verified_by_user_id AS varchar) FROM school_document WHERE id = ?", doc))
                .isEqualTo(admin.getId().toString());
    }

    // ================================================================== L3: branch lookup beyond 500 branches

    @Test
    @DisplayName("L3: with 520 branches, a branch beyond the first 500 is found by a scoped query (no in-memory scan)")
    void branchLookupBeyond500() throws Exception {
        School s = school("ACTIVE");
        School theirs = school("ACTIVE");
        String prefix = "B" + s.id().toString().substring(0, 6).toUpperCase() + "-";
        java.util.List<Object[]> rows = new java.util.ArrayList<>();
        for (int i = 0; i < 520; i++) {
            rows.add(new Object[]{s.id(), prefix + String.format("%04d", i), String.format("Branch %04d", i)});
        }
        tx.executeWithoutResult(st -> jdbc.batchUpdate(
                "INSERT INTO school_branch (school_id, branch_code, branch_name, is_main_branch, status) VALUES (?, ?, ?, false, 'ACTIVE')",
                rows));
        String last = prefix + "0519";                 // 520th by name: beyond the old 500-row window
        String theirCode = "BT" + theirs.id().toString().substring(0, 6).toUpperCase();
        tx.executeWithoutResult(st -> jdbc.update(
                "INSERT INTO school_branch (school_id, branch_code, branch_name, is_main_branch, status) VALUES (?, ?, 'Theirs', true, 'ACTIVE')",
                theirs.id(), theirCode));
        MockHttpSession web = webLogin(user(PlatformRole.PLATFORM_SUPER_ADMIN, null));
        String base = "/app/schools/" + s.code();

        Statistics stats = masterEmf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            stats.clear();
            MvcResult edit = mvc.perform(get(base + "/branches/" + last + "/edit").session(web)).andReturn();
            assertThat(edit.getResponse().getStatus()).isEqualTo(200);
            assertThat(edit.getResponse().getContentAsString()).contains("Branch 0519");
            long branchLoads = stats.getEntityStatistics(com.vidya.master.school.entity.SchoolBranch.class.getName()).getLoadCount();
            assertThat(branchLoads).as("branch entities loaded to open one branch").isLessThanOrEqualTo(2);

            stats.clear();
            mvc.perform(post(base + "/branches/" + last + "/status").session(web).with(csrf()).param("status", "INACTIVE"));
            assertThat(value("SELECT status FROM school_branch WHERE branch_code = ?", last)).isEqualTo("INACTIVE");
            assertThat(stats.getEntityStatistics(com.vidya.master.school.entity.SchoolBranch.class.getName()).getLoadCount())
                    .as("branch entities loaded to change one branch's status").isLessThanOrEqualTo(3);
        } finally {
            stats.setStatisticsEnabled(false);
        }

        // Another school's branch code through this school's URL: not found, nothing changed.
        assertThat(mvc.perform(get(base + "/branches/" + theirCode + "/edit").session(web)).andReturn().getResponse().getStatus())
                .isEqualTo(404);
        assertThat(mvc.perform(post(base + "/branches/" + theirCode + "/status").session(web).with(csrf())
                .param("status", "INACTIVE")).andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(value("SELECT status FROM school_branch WHERE branch_code = ?", theirCode)).isEqualTo("ACTIVE");

        // A contact on branch #520 is saved with that branch, and its edit form keeps it selectable.
        mvc.perform(post(base + "/contacts").session(web).with(csrf()).param("contactType", "PRINCIPAL")
                .param("fullName", "Far Branch").param("email", "far@school.test").param("phone", "+919800000009")
                .param("branchCode", last));
        String contactId = value("SELECT CAST(c.id AS varchar) FROM school_contact_detail c JOIN school_branch b ON b.id = c.branch_id "
                + "WHERE b.branch_code = ?", last);
        assertThat(contactId).isNotNull();
        String form = mvc.perform(get(base + "/contacts/" + contactId + "/edit").session(web)).andReturn().getResponse().getContentAsString();
        assertThat(form).contains("value=\"" + last + "\"");

        // Branch-code validation is unchanged: another school's code is a field error.
        String refused = mvc.perform(post(base + "/contacts").session(web).with(csrf()).param("contactType", "PRINCIPAL")
                .param("fullName", "Wrong School").param("email", "w@school.test").param("phone", "+919800000010")
                .param("branchCode", theirCode)).andReturn().getResponse().getContentAsString();
        assertThat(refused).contains("Choose one of this school&#39;s branches");
        assertThat(count("SELECT COUNT(*) FROM school_contact_detail WHERE full_name = 'Wrong School'")).isZero();
    }

    // ================================================================== L2: branch status failures

    @Test
    @DisplayName("L2: a database refusal becomes a flash message on the Branches tab; an unexpected error is a clean 500")
    void branchStatusDatabaseFailures() throws Exception {
        School s = school("ACTIVE");
        String code = "BF" + s.id().toString().substring(0, 6).toUpperCase();
        tx.executeWithoutResult(st -> jdbc.update(
                "INSERT INTO school_branch (school_id, branch_code, branch_name, is_main_branch, status) VALUES (?, ?, 'Annex', false, 'ACTIVE')",
                s.id(), code));
        MockHttpSession web = webLogin(user(PlatformRole.PLATFORM_SUPER_ADMIN, null));
        String fn = "fail_branch_" + s.id().toString().substring(0, 8);
        String url = "/app/schools/" + s.code() + "/branches/" + code + "/status";
        try {
            trigger(fn, code, "23514", "secret constraint detail");          // check_violation: an expected DB refusal
            MvcResult refused = mvc.perform(post(url).session(web).with(csrf()).param("status", "INACTIVE")).andReturn();
            assertThat(refused.getResponse().getRedirectedUrl()).isEqualTo("/app/schools/" + s.code() + "?tab=branches");
            assertThat((String) refused.getFlashMap().get("flashError"))
                    .contains("could not be updated").doesNotContain("secret").doesNotContain("23514");
            assertThat(value("SELECT status FROM school_branch WHERE branch_code = ?", code)).isEqualTo("ACTIVE");

            trigger(fn, code, "XX000", "secret internal detail");           // internal error: not an expected case
            MvcResult broken = mvc.perform(post(url).session(web).with(csrf()).param("status", "INACTIVE")).andReturn();
            assertThat(broken.getResponse().getStatus()).isEqualTo(500);
            assertThat(broken.getFlashMap().containsKey("flashSuccess")).isFalse();
            assertThat(broken.getResponse().getContentAsString()).doesNotContain("secret").doesNotContain("SQL")
                    .doesNotContain("Exception");
            assertThat(value("SELECT status FROM school_branch WHERE branch_code = ?", code)).isEqualTo("ACTIVE");
        } finally {
            tx.executeWithoutResult(st -> {
                jdbc.execute("DROP TRIGGER IF EXISTS " + fn + " ON school_branch");
                jdbc.execute("DROP FUNCTION IF EXISTS " + fn + "()");
            });
        }
    }

    private void trigger(String fn, String branchCode, String sqlState, String message) {
        tx.executeWithoutResult(st -> {
            jdbc.execute("DROP TRIGGER IF EXISTS " + fn + " ON school_branch");
            jdbc.execute("CREATE OR REPLACE FUNCTION " + fn + "() RETURNS trigger AS $$ BEGIN "
                    + "IF NEW.branch_code = '" + branchCode + "' THEN RAISE EXCEPTION '" + message + "' USING ERRCODE = '"
                    + sqlState + "'; END IF; RETURN NEW; END $$ LANGUAGE plpgsql");
            jdbc.execute("CREATE TRIGGER " + fn + " BEFORE UPDATE ON school_branch FOR EACH ROW EXECUTE FUNCTION " + fn + "()");
        });
    }

    // ================================================================== L4: KPI reconciliation

    @Test
    @DisplayName("L4: with schools in every status, Total equals all rows and each status card matches the database")
    void kpisReconcileWithDatabase() throws Exception {
        for (com.vidya.master.school.entity.SchoolStatus status : com.vidya.master.school.entity.SchoolStatus.values()) {
            school(status.name());
        }
        String html = mvc.perform(get("/app/schools").session(webLogin(user(PlatformRole.PLATFORM_SUPER_ADMIN, null))))
                .andReturn().getResponse().getContentAsString();
        Map<String, Long> cards = new java.util.LinkedHashMap<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("data-kpi=\"(\\w+)\".*?data-vd-count=\"(\\d+)\"", java.util.regex.Pattern.DOTALL).matcher(html);
        while (m.find()) {
            cards.put(m.group(1), Long.parseLong(m.group(2)));
        }
        assertThat(cards.get("total")).isEqualTo(count("SELECT COUNT(*) FROM school"));
        long sum = 0;
        for (com.vidya.master.school.entity.SchoolStatus status : com.vidya.master.school.entity.SchoolStatus.values()) {
            String key = status.name().toLowerCase(java.util.Locale.ROOT);
            assertThat(cards).as(key).containsKey(key);
            assertThat(cards.get(key)).as(key)
                    .isEqualTo(count("SELECT COUNT(*) FROM school WHERE status = '" + status.name() + "'")).isPositive();
            sum += cards.get(key);
        }
        assertThat(sum).as("status cards add up to Total").isEqualTo(cards.get("total"));
    }

    /** Runs a call as the given user, with the principal loaded from the database (as the real filters do). */
    private <T> T as(PlatformUser user, java.util.function.Supplier<T> call) {
        var principal = userDetailsService.loadPrincipal(user.getEmail(), null);
        var context = org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
        context.setAuthentication(org.springframework.security.authentication.UsernamePasswordAuthenticationToken
                .authenticated(principal, null, principal.getAuthorities()));
        org.springframework.security.core.context.SecurityContextHolder.setContext(context);
        try {
            return call.get();
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    private void asDo(PlatformUser user, Runnable call) {
        as(user, () -> {
            call.run();
            return null;
        });
    }

    private record School(UUID id, String code) {
    }

    private School school(String status) {
        UUID id = UUID.randomUUID();
        String code = "SCH-T" + id.toString().substring(0, 7).toUpperCase();
        tx.executeWithoutResult(s -> jdbc.update(
                "INSERT INTO school (id, school_code, school_name, email, status, board) VALUES (?, ?, ?, ?, ?, 'CBSE')",
                id, code, "Integration School " + code, code.toLowerCase() + "@school.test", status));
        return new School(id, code);
    }

    private String tenant(UUID schoolId, String status) {
        String code = "t_" + schoolId.toString().substring(0, 8);
        tx.executeWithoutResult(s -> jdbc.update(
                "INSERT INTO tenant (tenant_code, school_id, status, database_identifier, database_host, database_name, "
                        + "database_username_ref, database_password_ref) VALUES (?, ?, ?, ?, 'localhost', ?, 'REF_U', 'REF_P')",
                code, schoolId, status, code, "vidya_" + code));
        return code;
    }

    private void branch(UUID schoolId, boolean main) {
        String code = "BR-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        tx.executeWithoutResult(s -> jdbc.update(
                "INSERT INTO school_branch (school_id, branch_code, branch_name, is_main_branch, status) VALUES (?, ?, ?, ?, 'ACTIVE')",
                schoolId, code, "Branch " + code, main));
    }

    private UUID contact(UUID schoolId, String name) {
        UUID id = UUID.randomUUID();
        tx.executeWithoutResult(s -> jdbc.update(
                "INSERT INTO school_contact_detail (id, school_id, contact_type, full_name, email, phone, is_primary) "
                        + "VALUES (?, ?, 'PRINCIPAL', ?, 'p@school.test', '+911111111111', false)", id, schoolId, name));
        return id;
    }

    private UUID document(UUID schoolId, String url) {
        UUID id = UUID.randomUUID();
        tx.executeWithoutResult(s -> jdbc.update(
                "INSERT INTO school_document (id, school_id, document_type, document_name, file_url, verification_status) "
                        + "VALUES (?, ?, ?, 'NOC', ?, 'PENDING')",
                id, schoolId, com.vidya.master.school.entity.SchoolDocumentType.values()[0].name(), url));
        return id;
    }

    private PlatformUser user(PlatformRole role, UUID schoolId) {
        String id = UUID.randomUUID().toString().substring(0, 8);
        PlatformUser user = new PlatformUser("USR-SM-" + id.toUpperCase(),
                role.name().toLowerCase() + "-" + id + "@schools.test",
                passwordHash, "Test", role.name(), "+919800000000", role, schoolId);
        return userRepository.save(user);
    }

    private void override(PlatformUser user, String permissionCode, String effect) {
        tx.executeWithoutResult(s -> jdbc.update(
                "INSERT INTO user_permission_override (user_id, permission_id, effect, reason) "
                        + "SELECT ?, id, ?, 'Step 3.3 test' FROM access_permission WHERE permission_code = ?",
                user.getId(), effect, permissionCode));
        effectiveAccessService.evict(user.getId());
    }

    private String token(PlatformUser user) {
        UUID sessionId = sessionService.open(user, null, Instant.now().plus(Duration.ofHours(1))).getId();
        return jwtTokenProvider.generateAccessToken(user.getId(), user.getEmail(), user.getUserCode(),
                user.getPlatformRole().name(), user.getSchoolId(), null, sessionId);
    }

    /** Real form sign-in (POST /login with CSRF); returns the authenticated web session. */
    private MockHttpSession webLogin(PlatformUser user) throws Exception {
        MvcResult r = mvc.perform(post("/login").with(csrf())
                .param("email", user.getEmail()).param("password", PASSWORD)).andReturn();
        assertThat(r.getResponse().getRedirectedUrl()).as("login of " + user.getEmail()).isEqualTo("/app");
        return (MockHttpSession) r.getRequest().getSession(false);
    }

    private int webStatus(PlatformUser user, String url) throws Exception {
        return mvc.perform(get(url).session(webLogin(user))).andReturn().getResponse().getStatus();
    }

    private int apiStatus(MockHttpServletRequestBuilder request, String token) throws Exception {
        try {
            return mvc.perform(request.header("Authorization", "Bearer " + token)).andReturn().getResponse().getStatus();
        } catch (jakarta.servlet.ServletException ex) {
            // Tenant filter exceptions propagate in MockMvc; the container maps them to 403.
            if (ex.getCause() instanceof com.vidya.common.exception.TenantSuspendedException
                    || ex.getCause() instanceof com.vidya.common.exception.TenantAccessDeniedException) {
                return 403;
            }
            throw ex;
        }
    }

    private String value(String sql, Object arg) {
        return jdbc.queryForObject(sql, String.class, arg);
    }

    private long count(String sql) {
        Long n = jdbc.queryForObject(sql, Long.class);
        return n == null ? 0 : n;
    }
}
