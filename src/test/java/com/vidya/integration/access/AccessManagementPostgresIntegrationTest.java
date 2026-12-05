package com.vidya.integration.access;

import com.vidya.common.exception.BusinessException;
import com.vidya.security.access.dto.PermissionOverrideRequest;
import com.vidya.security.access.dto.PermissionRequest;
import com.vidya.security.access.dto.RoleRequest;
import com.vidya.security.access.entity.AccessPermission;
import com.vidya.security.access.entity.UserPermissionOverride;
import com.vidya.security.access.service.AccessExplanation;
import com.vidya.security.access.service.EffectiveAccessService;
import com.vidya.security.accessmanagement.AccessManagementViews;
import com.vidya.security.accessmanagement.PlatformAccessManagementService;
import com.vidya.security.access.AccessScope;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.access.AccessDeniedException;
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
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Step 3.6: Platform Access Management end to end against PostgreSQL and Redis containers: real sign-in
 * (form and JWT), permissions and overrides resolved from the database, method security, the real services,
 * the {@code /api/v1/admin/access} API, the {@code /app/access} pages and the audit log. Every account and
 * role is created by the test itself in throw-away containers.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@Testcontainers
class AccessManagementPostgresIntegrationTest {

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
        r.add("vidya.security.jwt.secret", () -> "step-3-6-access-management-integration-test-secret-256-bits!");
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
    @Autowired private PlatformAccessManagementService access;
    @Autowired @Qualifier("masterDataSource") private DataSource masterDataSource;
    @Autowired @Qualifier("masterEntityManagerFactory") private EntityManagerFactory masterEmf;
    @Autowired @Qualifier("masterTransactionManager") private PlatformTransactionManager masterTx;

    private MockMvc mvc;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private String passwordHash;
    private PlatformUser admin;
    private PlatformUser root;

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
        root = user(PlatformRole.PLATFORM_SUPER_ADMIN);
    }

    // ================================================================== REST scope

    @Test
    @DisplayName("REST /api/v1/admin/access: anonymous 401; community and school accounts 403 even with granted permissions")
    void restRequiresPlatformAccount() throws Exception {
        PlatformUser community = user(PlatformRole.COMMUNITY_ADMIN);
        PlatformUser owner = user(PlatformRole.SCHOOL_OWNER);
        // Grant overrides inserted directly: the platform rules would refuse these, which is the point of the scope check.
        for (PlatformUser u : List.of(community, owner)) {
            override(u, "ACCESS_CONTROL_READ", "GRANT");
            override(u, "ACCESS_CONTROL_MANAGE", "GRANT");
        }
        PlatformUser target = user(PlatformRole.PLATFORM_STAFF);
        assertThat(mvc.perform(get("/api/v1/admin/access/roles")).andReturn().getResponse().getStatus()).isEqualTo(401);
        for (PlatformUser u : List.of(community, owner)) {
            String t = token(u);
            for (MockHttpServletRequestBuilder r : List.of(get("/api/v1/admin/access/roles"), get("/api/v1/admin/access/permissions"),
                    get("/api/v1/admin/access/users/" + target.getId() + "/effective-access"),
                    json(put("/api/v1/admin/access/users/" + target.getId() + "/permission-overrides"),
                            "{\"permissionCode\":\"SCHOOL_READ\",\"effect\":\"GRANT\",\"reason\":\"x\"}"),
                    post("/api/v1/admin/access/cache/evict"))) {
                assertThat(status(r, t)).as(u.getPlatformRole() + " " + r.buildRequest(context.getServletContext()).getRequestURI())
                        .isIn(401, 403);
            }
        }
        assertThat(count("SELECT COUNT(*) FROM user_permission_override WHERE user_id = '" + target.getId() + "'")).isZero();
        assertThat(status(get("/api/v1/admin/access/roles"), token(admin))).isEqualTo(200);
        assertThat(status(get("/api/v1/admin/access/roles"), token(user(PlatformRole.PLATFORM_STAFF)))).isEqualTo(403);

        // Web pages: same rule.
        for (PlatformUser u : List.of(community)) {
            MockHttpSession web = webLogin(u);
            assertThat(mvc.perform(get("/app/access").session(web)).andReturn().getResponse().getStatus()).isEqualTo(403);
        }
    }

    @Test
    @DisplayName("REST: nobody changes their own access; removing one's own DENY (the old escalation path) is refused")
    void restSelfChangesRefused() throws Exception {
        PlatformUser a = user(PlatformRole.PLATFORM_ADMIN);
        override(a, "AUDIT_READ", "DENY");
        UUID own = overrideId(a, "AUDIT_READ");
        String t = token(a);
        assertThat(status(delete("/api/v1/admin/access/users/" + a.getId() + "/permission-overrides/" + own), t)).isEqualTo(403);
        assertThat(status(json(put("/api/v1/admin/access/users/" + a.getId() + "/permission-overrides"),
                "{\"permissionCode\":\"SESSION_MANAGE\",\"effect\":\"GRANT\",\"reason\":\"me\"}"), t)).isEqualTo(403);
        assertThat(status(json(post("/api/v1/admin/access/users/" + a.getId() + "/roles"),
                "{\"roleId\":\"" + roleId("PLATFORM_STAFF") + "\"}"), t)).isEqualTo(403);
        assertThat(count("SELECT COUNT(*) FROM user_permission_override WHERE id = '" + own + "'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM user_permission_override WHERE user_id = '" + a.getId() + "'")).isEqualTo(1);

        // A platform admin cannot change a super user's access through the API.
        assertThat(status(json(put("/api/v1/admin/access/users/" + root.getId() + "/permission-overrides"),
                "{\"permissionCode\":\"SCHOOL_READ\",\"effect\":\"DENY\",\"reason\":\"x\"}"), token(admin))).isEqualTo(403);
    }

    @Test
    @DisplayName("REST: critical permissions cannot be deactivated or re-scoped; only a super user defines permissions; changes audited")
    void restPermissionProtection() throws Exception {
        UUID manage = permissionId("ACCESS_CONTROL_MANAGE");
        String body = "{\"name\":\"Manage access\",\"active\":false}";
        assertThat(status(json(put("/api/v1/admin/access/permissions/" + manage), body), token(root))).isIn(400, 422);
        assertThat(status(json(put("/api/v1/admin/access/permissions/" + manage), "{\"name\":\"Manage access\",\"scope\":\"SCHOOL\"}"),
                token(root))).isIn(400, 422);
        assertThat(count("SELECT COUNT(*) FROM access_permission WHERE permission_code = 'ACCESS_CONTROL_MANAGE' AND is_active AND scope = 'PLATFORM'"))
                .isEqualTo(1);
        assertThat(status(json(post("/api/v1/admin/access/permissions"),
                "{\"code\":\"STEP36_X\",\"name\":\"X\",\"moduleCode\":\"GENERAL\",\"scope\":\"PLATFORM\"}"), token(admin))).isEqualTo(403);
        assertThat(count("SELECT COUNT(*) FROM access_permission WHERE permission_code = 'STEP36_X'")).isZero();
        String code = "STEP36_" + shortId().toUpperCase().replace('-', '_');
        assertThat(status(json(post("/api/v1/admin/access/permissions"),
                "{\"code\":\"" + code + "\",\"name\":\"X\",\"moduleCode\":\"GENERAL\",\"scope\":\"PLATFORM\"}"), token(root))).isIn(200, 201);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'ACCESS_PERMISSION' AND action = 'CREATE' AND performed_by = '"
                + root.getId() + "' AND new_value->>'code' = '" + code + "'")).isEqualTo(1);
    }

    @Test
    @DisplayName("REST: a platform admin cannot deactivate a system role or strip its critical permissions; the school API is unchanged")
    void restSystemRoles() throws Exception {
        UUID platformAdmin = roleId("PLATFORM_ADMIN");
        String t = token(admin);
        assertThat(status(delete("/api/v1/admin/access/roles/" + platformAdmin + "/permissions/ACCESS_CONTROL_MANAGE"), t)).isEqualTo(403);
        assertThat(status(json(put("/api/v1/admin/access/roles/" + platformAdmin), "{\"name\":\"Platform Admin\",\"active\":false}"), t))
                .isEqualTo(403);
        assertThat(status(json(put("/api/v1/admin/access/roles/" + platformAdmin + "/permissions"), "{\"permissionCodes\":[\"AUDIT_READ\"]}"), t))
                .isEqualTo(403);
        assertThat(count("SELECT COUNT(*) FROM access_role_permission rp JOIN access_role r ON r.id = rp.role_id "
                + "JOIN access_permission p ON p.id = rp.permission_id WHERE r.role_code = 'PLATFORM_ADMIN' AND r.school_id IS NULL "
                + "AND p.permission_code = 'ACCESS_CONTROL_MANAGE'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM access_role WHERE role_code = 'PLATFORM_ADMIN' AND school_id IS NULL AND is_active")).isEqualTo(1);
    }

    // ================================================================== roles

    @Test
    @DisplayName("Roles: create, rename, add/remove permissions, deactivate, delete — each audited with the actor; holders affected at once")
    void roleLifecycle() throws Exception {
        String code = "STEP36_" + shortId().toUpperCase();
        MockHttpSession web = webLogin(admin);
        Map<String, Object> created = flash(post("/app/access/roles").with(csrf()).session(web)
                .param("code", code).param("name", "Desk").param("scope", "PLATFORM"));
        assertThat(created).containsKey("flashSuccess");
        UUID id = roleId(code);
        assertThat(count("SELECT COUNT(*) FROM access_role WHERE id = '" + id + "' AND is_active AND NOT is_system AND scope = 'PLATFORM'"))
                .isEqualTo(1);

        // Forged scope: a school role cannot be created here.
        assertThat(mvc.perform(post("/app/access/roles").with(csrf()).session(web).param("code", code + "_S").param("name", "S")
                .param("scope", "SCHOOL")).andReturn().getResponse().getContentAsString()).contains("Choose a platform or community scope.");
        assertThat(count("SELECT COUNT(*) FROM access_role WHERE role_code = '" + code + "_S'")).isZero();

        String path = "/app/access/roles/" + code;
        UUID schoolRead = permissionId("SCHOOL_READ");
        assertThat(flash(post(path + "/permissions").with(csrf()).session(web).param("permissionId", schoolRead.toString())))
                .containsKey("flashSuccess");
        // A permission the admin does not hold cannot be added (PAYMENT_PROCESS is not part of PLATFORM_ADMIN's grants).
        UUID notHeld = jdbc.queryForObject("SELECT id FROM access_permission p WHERE is_active AND scope = 'PLATFORM' AND NOT EXISTS ("
                + "SELECT 1 FROM access_role_permission rp JOIN access_role r ON r.id = rp.role_id WHERE rp.permission_id = p.id "
                + "AND r.role_code = 'PLATFORM_ADMIN' AND r.school_id IS NULL) LIMIT 1", UUID.class);
        assertThat(flash(post(path + "/permissions").with(csrf()).session(web).param("permissionId", notHeld.toString())))
                .containsKey("flashError");

        PlatformUser holder = user(PlatformRole.PLATFORM_STAFF);
        as(admin, () -> access.assignRole(holder.getId(), id, null, "Cover"));
        assertThat(effectiveAccessService.resolveFresh(holder).permissions()).contains("SCHOOL_READ");

        long v = jdbc.queryForObject("SELECT version FROM access_role WHERE id = ?", Long.class, id);
        assertThat(flash(post(path + "/edit").with(csrf()).session(web).param("name", "Help desk").param("version", String.valueOf(v))))
                .containsKey("flashSuccess");
        assertThat(flash(post(path + "/edit").with(csrf()).session(web).param("name", "Stale").param("version", String.valueOf(v))))
                .containsKey("flashError"); // stale version
        long v2 = jdbc.queryForObject("SELECT version FROM access_role WHERE id = ?", Long.class, id);
        assertThat(flash(post(path + "/status").with(csrf()).session(web).param("active", "false").param("version", String.valueOf(v2))))
                .containsKey("flashSuccess");
        assertThat(effectiveAccessService.getAccess(userRepository.findById(holder.getId()).orElseThrow()).permissions())
                .doesNotContain("SCHOOL_READ"); // deactivation applies at once (cache evicted after commit)

        String page = page(web, path);
        assertThat(page).contains("Help desk", "SCHOOL_READ", holder.getUserCode());
        assertThat(flash(post(path + "/permissions/" + schoolRead + "/remove").with(csrf()).session(web))).containsKey("flashSuccess");
        assertThat(flash(post(path + "/delete").with(csrf()).session(web))).containsKey("flashSuccess");
        assertThat(count("SELECT COUNT(*) FROM access_role WHERE id = '" + id + "'")).isZero();

        List<String> actions = jdbc.queryForList("SELECT action FROM audit_log WHERE entity_type = 'ACCESS_ROLE' AND entity_id = ? "
                + "AND performed_by = ? ORDER BY created_at", String.class, id, admin.getId());
        assertThat(actions).containsExactly("CREATE", "UPDATE", "UPDATE", "STATUS_CHANGE", "UPDATE", "DELETE");
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'PLATFORM_USER' AND entity_id = '" + holder.getId()
                + "' AND new_value->>'roleAssigned' = '" + code + "'")).isEqualTo(1);

        // System roles cannot be deleted; the super-user role cannot be changed at all.
        assertThat(flash(post("/app/access/roles/PLATFORM_STAFF/delete").with(csrf()).session(web))).containsKey("flashError");
        assertThat(flash(post("/app/access/roles/PLATFORM_SUPER_ADMIN/permissions").with(csrf()).session(web)
                .param("permissionId", schoolRead.toString()))).containsKey("flashError");
    }

    @Test
    @DisplayName("Role directory and catalogue: database search, filters, sorting, paging; counts batched (no N+1)")
    void directoriesAndQueries() throws Exception {
        String tag = "Q" + shortId().toUpperCase();
        for (int i = 0; i < 21; i++) {
            String code = "STEP36_" + tag + "_" + i;
            AccessScope scope = i % 2 == 0 ? AccessScope.PLATFORM : AccessScope.COMMUNITY;
            String name = "Query " + tag + " " + i;
            as(root, () -> access.createRole(new AccessManagementViews.RoleCommand(code, name, null, scope)));
        }
        var page = as(admin, () -> access.roles(new AccessManagementViews.RoleCriteria(tag.toLowerCase(), AccessScope.COMMUNITY, true),
                PageRequest.of(0, 5, Sort.by("code"))));
        assertThat(page.getTotalElements()).isEqualTo(10);
        assertThat(page.getContent()).hasSize(5).allSatisfy(r -> assertThat(r.scope()).isEqualTo(AccessScope.COMMUNITY));
        var inactive = as(admin, () -> access.roles(new AccessManagementViews.RoleCriteria(tag.toLowerCase(), null, false),
                PageRequest.of(0, 5)));
        assertThat(inactive.getTotalElements()).isZero();

        var catalogue = as(admin, () -> access.permissions(new AccessManagementViews.PermissionCriteria("access_control", null,
                AccessPermission.PermissionScope.PLATFORM), PageRequest.of(0, 50, Sort.by("code"))));
        assertThat(catalogue.getContent()).extracting(AccessManagementViews.PermissionRow::code)
                .contains("ACCESS_CONTROL_READ", "ACCESS_CONTROL_MANAGE");
        assertThat(catalogue.getContent()).filteredOn(AccessManagementViews.PermissionRow::critical).hasSizeGreaterThanOrEqualTo(2);

        MockHttpSession web = webLogin(admin);
        Statistics stats = masterEmf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            statements(stats, web, tag, 10);
            long small = statements(stats, web, tag, 10);
            long large = statements(stats, web, tag, 20);
            assertThat(large).as("statements for 20 rows vs 10 rows").isEqualTo(small);
        } finally {
            stats.setStatisticsEnabled(false);
        }
    }

    // ================================================================== assignments and overrides

    @Test
    @DisplayName("DENY applies on the very next request (JWT and web session); removing it restores access; GRANT likewise")
    void overridesTakeEffectImmediately() throws Exception {
        PlatformUser target = user(PlatformRole.PLATFORM_ADMIN);
        String bearer = token(target);
        MockHttpSession targetWeb = webLogin(target);
        assertThat(status(get("/api/v1/admin/access/roles"), bearer)).isEqualTo(200);
        assertThat(mvc.perform(get("/app/access").session(targetWeb)).andReturn().getResponse().getStatus()).isEqualTo(200);

        MockHttpSession web = webLogin(root);
        String path = "/app/access/users/" + target.getUserCode();
        UUID read = permissionId("ACCESS_CONTROL_READ");
        assertThat(flash(post(path + "/overrides").with(csrf()).session(web).param("permissionId", read.toString())
                .param("effect", "DENY").param("reason", "Investigation"))).containsKey("flashSuccess");
        assertThat(status(get("/api/v1/admin/access/roles"), bearer)).isEqualTo(403);
        assertThat(mvc.perform(get("/app/access").session(targetWeb)).andReturn().getResponse().getStatus()).isEqualTo(403);

        // Effective access shows the denial and its source; explain agrees with the evaluation used for requests.
        AccessManagementViews.UserExplanation x = as(admin, () -> access.explain(target.getUserCode()).orElseThrow());
        AccessExplanation.Line line = x.explanation().permissions().stream().filter(l -> l.code().equals("ACCESS_CONTROL_READ"))
                .findFirst().orElseThrow();
        assertThat(line.outcome()).isEqualTo(AccessExplanation.Outcome.DENIED);
        assertThat(line.fromRoles()).contains("Platform Admin");
        assertThat(x.explanation().permissions().stream().filter(AccessExplanation.Line::allowed).map(AccessExplanation.Line::code)
                .collect(Collectors.toSet())).isEqualTo(effectiveAccessService.resolveFresh(target).permissions());
        assertThat(page(web, path + "/effective")).contains("data-outcome=\"DENIED\"", "Deny override");

        UUID ov = overrideId(target, "ACCESS_CONTROL_READ");
        assertThat(flash(post(path + "/overrides/" + ov + "/remove").with(csrf()).session(web))).containsKey("flashSuccess");
        assertThat(status(get("/api/v1/admin/access/roles"), bearer)).isEqualTo(200);
        assertThat(mvc.perform(get("/app/access").session(targetWeb)).andReturn().getResponse().getStatus()).isEqualTo(200);

        // GRANT to a staff account, then audit rows with the authenticated actor.
        PlatformUser staff = user(PlatformRole.PLATFORM_STAFF);
        String staffBearer = token(staff);
        assertThat(status(get("/api/v1/admin/access/roles"), staffBearer)).isEqualTo(403);
        assertThat(flash(post("/app/access/users/" + staff.getUserCode() + "/overrides").with(csrf()).session(web)
                .param("permissionId", read.toString()).param("effect", "GRANT").param("reason", "Audit help"))).containsKey("flashSuccess");
        assertThat(status(get("/api/v1/admin/access/roles"), staffBearer)).isEqualTo(200);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'PLATFORM_USER' AND entity_id = '" + target.getId()
                + "' AND performed_by = '" + root.getId() + "' AND (new_value->>'overrideSet' = 'ACCESS_CONTROL_READ' "
                + "OR new_value->>'overrideRemoved' = 'ACCESS_CONTROL_READ')")).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'PLATFORM_USER' AND entity_id = '" + staff.getId()
                + "' AND new_value->>'effect' = 'GRANT' AND new_value->>'reason' = 'Audit help'")).isEqualTo(1);
    }

    @Test
    @DisplayName("Overrides: grant only what you hold; lift a DENY only for a permission you hold; no platform GRANT to community")
    void overrideRules() throws Exception {
        PlatformUser target = user(PlatformRole.PLATFORM_STAFF);
        PlatformUser community = user(PlatformRole.COMMUNITY_ADMIN);
        UUID notHeld = jdbc.queryForObject("SELECT id FROM access_permission p WHERE is_active AND scope = 'PLATFORM' AND NOT EXISTS ("
                + "SELECT 1 FROM access_role_permission rp JOIN access_role r ON r.id = rp.role_id WHERE rp.permission_id = p.id "
                + "AND r.role_code = 'PLATFORM_ADMIN' AND r.school_id IS NULL) LIMIT 1", UUID.class);
        assertThatThrownBy(() -> as(admin, () -> access.setOverride(target.getId(), notHeld, UserPermissionOverride.Effect.GRANT, "x", null)))
                .isInstanceOf(AccessDeniedException.class);
        // A super user denies it; the admin (who does not hold it) cannot lift the denial.
        as(root, () -> access.setOverride(target.getId(), notHeld, UserPermissionOverride.Effect.DENY, "Hold", null));
        UUID denial = jdbc.queryForObject("SELECT id FROM user_permission_override WHERE user_id = ? AND permission_id = ?",
                UUID.class, target.getId(), notHeld);
        assertThatThrownBy(() -> as(admin, () -> access.removeOverride(target.getId(), denial))).isInstanceOf(AccessDeniedException.class);
        assertThat(count("SELECT COUNT(*) FROM user_permission_override WHERE id = '" + denial + "'")).isEqualTo(1);

        assertThatThrownBy(() -> as(root, () -> access.setOverride(community.getId(), permissionId("ACCESS_CONTROL_READ"),
                UserPermissionOverride.Effect.GRANT, "x", null))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> as(root, () -> access.setOverride(target.getId(), permissionId("SCHOOL_READ"),
                UserPermissionOverride.Effect.DENY, " ", null))).isInstanceOf(BusinessException.class); // reason required
        assertThatThrownBy(() -> as(root, () -> access.setOverride(target.getId(), permissionId("SCHOOL_READ"),
                UserPermissionOverride.Effect.DENY, "x", Instant.now().minusSeconds(60)))).isInstanceOf(BusinessException.class);
        // Own account and other accounts' override ids.
        assertThatThrownBy(() -> as(admin, () -> access.setOverride(admin.getId(), permissionId("SCHOOL_READ"),
                UserPermissionOverride.Effect.DENY, "x", null))).isInstanceOf(AccessDeniedException.class);
        PlatformUser other = user(PlatformRole.PLATFORM_STAFF);
        assertThatThrownBy(() -> as(root, () -> access.removeOverride(other.getId(), denial)))
                .isInstanceOf(com.vidya.common.exception.ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("Assignments: validity, revoke, history; a role whose permissions you lack cannot be assigned or revoked")
    void assignments() throws Exception {
        PlatformUser target = user(PlatformRole.PLATFORM_STAFF);
        UUID adminRole = roleId("PLATFORM_ADMIN");
        Instant until = Instant.now().plus(Duration.ofDays(5));
        assertThat(as(admin, () -> access.assignRole(target.getId(), adminRole, until, "Cover"))).isEqualTo("Platform Admin");
        assertThat(effectiveAccessService.resolveFresh(target).permissions()).contains("ACCESS_CONTROL_MANAGE");
        UUID assignment = jdbc.queryForObject("SELECT id FROM user_role_assignment WHERE user_id = ? AND role_id = ?", UUID.class,
                target.getId(), adminRole);
        assertThat(jdbc.queryForObject("SELECT valid_until FROM user_role_assignment WHERE id = ?", java.sql.Timestamp.class, assignment)
                .toInstant()).isCloseTo(until, org.assertj.core.api.Assertions.within(1, java.time.temporal.ChronoUnit.SECONDS));
        // The super-user role is never assignable by a platform admin.
        assertThatThrownBy(() -> as(admin, () -> access.assignRole(target.getId(), roleId("PLATFORM_SUPER_ADMIN"), null, null)))
                .isInstanceOf(BusinessException.class);
        // A community role is not assignable to a platform account (scope).
        var userAccess = as(admin, () -> access.user(target.getUserCode()).orElseThrow());
        assertThat(userAccess.assignable()).extracting(AccessManagementViews.RoleOption::scope).doesNotContain(AccessScope.COMMUNITY);
        assertThat(userAccess.history()).isNotEmpty();

        assertThat(as(admin, () -> access.revokeRole(target.getId(), assignment))).isEqualTo("Platform Admin");
        assertThat(effectiveAccessService.resolveFresh(target).permissions()).doesNotContain("ACCESS_CONTROL_MANAGE");
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'PLATFORM_USER' AND entity_id = '" + target.getId()
                + "' AND new_value->>'roleRevoked' = 'PLATFORM_ADMIN' AND performed_by = '" + admin.getId() + "'")).isEqualTo(1);
        var overview = as(admin, () -> access.overview());
        assertThat(overview.recent()).isNotEmpty();
    }

    @Test
    @DisplayName("Lockout: a Super Admin cannot be denied a critical permission when no other usable one remains, also concurrently")
    void lastSuperAdminDeny() throws Exception {
        PlatformUser x = user(PlatformRole.PLATFORM_SUPER_ADMIN);
        PlatformUser y = user(PlatformRole.PLATFORM_SUPER_ADMIN);
        List<UUID> parked = jdbc.queryForList("SELECT id FROM platform_user WHERE status = 'ACTIVE' AND id NOT IN (?, ?) AND ("
                + "platform_role = 'PLATFORM_SUPER_ADMIN' OR id IN (SELECT a.user_id FROM user_role_assignment a "
                + "JOIN access_role r ON r.id = a.role_id WHERE r.grants_all_permissions))", UUID.class, x.getId(), y.getId());
        parked.forEach(id -> write("UPDATE platform_user SET status = 'INACTIVE' WHERE id = ?", id));
        try {
            UUID manage = permissionId("ACCESS_CONTROL_MANAGE");
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<Object> f1 = pool.submit(() -> { start.await(); return deny(x, y, manage); });
                Future<Object> f2 = pool.submit(() -> { start.await(); return deny(y, x, manage); });
                start.countDown();
                List<Object> results = new ArrayList<>(List.of(f1.get(60, TimeUnit.SECONDS), f2.get(60, TimeUnit.SECONDS)));
                assertThat(results).filteredOn(o -> o instanceof String).hasSize(1);
                assertThat(results).filteredOn(o -> o instanceof BusinessException).hasSize(1);
            } finally {
                pool.shutdownNow();
            }
            assertThat(count("SELECT COUNT(*) FROM user_permission_override WHERE effect = 'DENY' AND permission_id = '" + manage
                    + "' AND user_id IN ('" + x.getId() + "', '" + y.getId() + "')")).isEqualTo(1);
            PlatformUser denied = count("SELECT COUNT(*) FROM user_permission_override WHERE user_id = '" + x.getId() + "'") == 1 ? x : y;
            PlatformUser last = denied == x ? y : x;
            assertThat(userRepository.countUsableSuperUsersExcept(denied.getId())).isEqualTo(1);
            assertThat(userRepository.countUsableSuperUsersExcept(last.getId())).isZero();
            // The remaining usable one cannot be denied any critical permission (here by a parked, unusable super user).
            for (String code : List.of("ACCESS_CONTROL_READ", "ACCESS_CONTROL_MANAGE", "USER_READ", "USER_UPDATE")) {
                assertThatThrownBy(() -> as(root, () -> access.setOverride(last.getId(), permissionId(code),
                        UserPermissionOverride.Effect.DENY, "x", null)))
                        .as(code).isInstanceOf(BusinessException.class).hasMessageContaining("last usable Super Admin");
            }
            assertThat(count("SELECT COUNT(*) FROM user_permission_override WHERE user_id = '" + last.getId() + "'")).isZero();
            // A non-critical denial is still allowed.
            assertThat(as(root, () -> access.setOverride(last.getId(), permissionId("SCHOOL_READ"),
                    UserPermissionOverride.Effect.DENY, "x", null))).isEqualTo("SCHOOL_READ");
            write("DELETE FROM user_permission_override WHERE user_id = ?", last.getId());
            effectiveAccessService.evict(last.getId());
            write("DELETE FROM user_permission_override WHERE user_id = ?", denied.getId());
            effectiveAccessService.evict(denied.getId());
        } finally {
            parked.forEach(id -> write("UPDATE platform_user SET status = 'ACTIVE' WHERE id = ?", id));
        }
    }

    private Object deny(PlatformUser actor, PlatformUser target, UUID permission) {
        try {
            return as(actor, () -> access.setOverride(target.getId(), permission, UserPermissionOverride.Effect.DENY, "Concurrent", null));
        } catch (RuntimeException ex) {
            return ex;
        }
    }

    // ================================================================== fixtures

    private long statements(Statistics stats, MockHttpSession web, String tag, int size) throws Exception {
        stats.clear();
        MvcResult r = mvc.perform(get("/app/access/roles").param("q", tag).param("size", String.valueOf(size)).session(web)).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        long rows = r.getResponse().getContentAsString().split("data-role=\"", -1).length - 1;
        assertThat(rows).isEqualTo(size);
        return stats.getPrepareStatementCount();
    }

    private UUID roleId(String code) {
        return jdbc.queryForObject("SELECT id FROM access_role WHERE role_code = ? AND school_id IS NULL", UUID.class, code);
    }

    private UUID permissionId(String code) {
        return jdbc.queryForObject("SELECT id FROM access_permission WHERE permission_code = ?", UUID.class, code);
    }

    private UUID overrideId(PlatformUser u, String code) {
        return jdbc.queryForObject("SELECT o.id FROM user_permission_override o JOIN access_permission p ON p.id = o.permission_id "
                + "WHERE o.user_id = ? AND p.permission_code = ?", UUID.class, u.getId(), code);
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder r, String body) {
        return r.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private Map<String, Object> flash(MockHttpServletRequestBuilder request) throws Exception {
        MvcResult r = mvc.perform(request).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getRequest().getRequestURI()).isEqualTo(302);
        return r.getFlashMap();
    }

    private String page(MockHttpSession web, String path) throws Exception {
        MvcResult r = mvc.perform(get(path).session(web)).andReturn();
        assertThat(r.getResponse().getStatus()).as(path).isEqualTo(200);
        return r.getResponse().getContentAsString();
    }

    private int status(MockHttpServletRequestBuilder request, String bearer) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + bearer)).andReturn().getResponse().getStatus();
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
        PlatformUser user = new PlatformUser("USR-AM-" + id.toUpperCase(), role.name().toLowerCase() + "-" + id + "@access.test",
                passwordHash, "Test", role.name(), "+919800000000", role, schoolId);
        return userRepository.save(user);
    }

    private UUID school() {
        UUID id = UUID.randomUUID();
        String code = "AMSCH" + id.toString().substring(0, 8).toUpperCase();
        write("INSERT INTO school (id, school_code, school_name, email, status) VALUES (?, ?, ?, ?, 'ACTIVE')",
                id, code, "Access Management School " + code, code.toLowerCase() + "@school.test");
        return id;
    }

    private void override(PlatformUser user, String permissionCode, String effect) {
        write("INSERT INTO user_permission_override (user_id, permission_id, effect, reason) "
                + "SELECT ?, id, ?, 'Step 3.6 test' FROM access_permission WHERE permission_code = ?", user.getId(), effect, permissionCode);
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
