package com.vidya.integration.users;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.security.access.service.EffectiveAccessService;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.jwt.JwtTokenProvider;
import com.vidya.security.repository.PlatformUserRepository;
import com.vidya.security.service.PlatformUserDetailsService;
import com.vidya.security.session.service.SessionService;
import com.vidya.security.usermanagement.AccountAction;
import com.vidya.security.usermanagement.PlatformUserManagementService;
import com.vidya.security.usermanagement.UserManagementViews;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Step 3.5: Platform User Management end to end against PostgreSQL and Redis containers: real form sign-in
 * and CSRF, permissions and overrides resolved from the database, method security, the real service, the
 * session store, the web session and JWT filters, and the audit log. Every account is created by the test
 * itself in throw-away containers.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@Testcontainers
class UserManagementPostgresIntegrationTest {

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
        r.add("vidya.security.jwt.secret", () -> "step-3-5-user-management-integration-test-secret-256-bits!!");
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
    @Autowired private PlatformUserManagementService users;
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

    // ================================================================== directory

    @Test
    @DisplayName("Directory: search, filters, sorting and paging run in the database; school accounts are not listed")
    void directory() throws Exception {
        String tag = shortId();
        PlatformUser a = user(PlatformRole.PLATFORM_STAFF, "Zara", "Dir" + tag);
        PlatformUser b = user(PlatformRole.PLATFORM_STAFF, "Arun", "Dir" + tag);
        PlatformUser c = user(PlatformRole.COMMUNITY_ADMIN, "Mira", "Dir" + tag);
        PlatformUser school = user(PlatformRole.TEACHER, "Tara", "Dir" + tag);
        write("UPDATE platform_user SET status = 'SUSPENDED' WHERE id = ?", b.getId());
        write("UPDATE platform_user SET locked_until = NOW() + INTERVAL '1 hour' WHERE id = ?", c.getId());

        var all = as(admin, () -> users.search(criteria("dir" + tag, Set.of(), Set.of(), null,
                UserManagementViews.LockFilter.ANY), PageRequest.of(0, 10, Sort.by("firstName"))));
        assertThat(all.getContent()).extracting(UserManagementViews.UserRow::userCode)
                .containsExactly(b.getUserCode(), c.getUserCode(), a.getUserCode()); // teacher excluded, sorted by name
        assertThat(all.getContent()).allSatisfy(r -> assertThat(r.userCode()).isNotEqualTo(school.getUserCode()));

        var byEmail = as(admin, () -> users.search(criteria(a.getEmail().toUpperCase(), Set.of(), Set.of(), null,
                UserManagementViews.LockFilter.ANY), PageRequest.of(0, 10)));
        assertThat(byEmail.getContent()).extracting(UserManagementViews.UserRow::userCode).containsExactly(a.getUserCode());

        var suspended = as(admin, () -> users.search(criteria("dir" + tag, Set.of(), Set.of(UserStatus.SUSPENDED), null,
                UserManagementViews.LockFilter.ANY), PageRequest.of(0, 10)));
        assertThat(suspended.getContent()).extracting(UserManagementViews.UserRow::userCode).containsExactly(b.getUserCode());

        var locked = as(admin, () -> users.search(criteria("dir" + tag, Set.of(), Set.of(), null,
                UserManagementViews.LockFilter.LOCKED), PageRequest.of(0, 10)));
        assertThat(locked.getContent()).extracting(UserManagementViews.UserRow::userCode).containsExactly(c.getUserCode());
        assertThat(locked.getContent().getFirst().locked()).isTrue();

        var community = as(admin, () -> users.search(criteria("dir" + tag, Set.of(PlatformRole.COMMUNITY_ADMIN), Set.of(), null,
                UserManagementViews.LockFilter.ANY), PageRequest.of(0, 10)));
        assertThat(community.getContent()).hasSize(1);
        var forcedSchool = as(admin, () -> users.search(criteria("dir" + tag, Set.of(PlatformRole.TEACHER), Set.of(), null,
                UserManagementViews.LockFilter.ANY), PageRequest.of(0, 10)));
        assertThat(forcedSchool.getContent()).isEmpty();

        var page2 = as(admin, () -> users.search(criteria("dir" + tag, Set.of(), Set.of(), null,
                UserManagementViews.LockFilter.ANY), PageRequest.of(1, 2, Sort.by("firstName"))));
        assertThat(page2.getTotalElements()).isEqualTo(3);
        assertThat(page2.getContent()).extracting(UserManagementViews.UserRow::userCode).containsExactly(a.getUserCode());

        // Role filter: an assigned global role matches as well as the account type.
        as(admin, () -> users.assignRole(a.getId(), roleId("PLATFORM_ADMIN"), null));
        var byRole = as(admin, () -> users.search(criteria("dir" + tag, Set.of(), Set.of(), "PLATFORM_ADMIN",
                UserManagementViews.LockFilter.ANY), PageRequest.of(0, 10)));
        assertThat(byRole.getContent()).extracting(UserManagementViews.UserRow::userCode).containsExactly(a.getUserCode());
        assertThat(byRole.getContent().getFirst().roles()).containsExactly("PLATFORM_STAFF", "PLATFORM_ADMIN");

        var none = as(admin, () -> users.search(criteria("no-such-user-" + tag, Set.of(), Set.of(), null,
                UserManagementViews.LockFilter.ANY), PageRequest.of(0, 10)));
        assertThat(none.getTotalElements()).isZero();

        // Through the page: rendered by code, never by database id.
        String html = page(webLogin(admin), "/app/users?q=dir" + tag);
        assertThat(html).contains(a.getUserCode(), b.getUserCode(), c.getUserCode())
                .doesNotContain(school.getUserCode()).doesNotContain(a.getId().toString());
    }

    @Test
    @DisplayName("Directory: the statement count does not grow with the page size (no N+1)")
    void directoryWithoutNPlusOne() throws Exception {
        String tag = shortId();
        for (int i = 0; i < 24; i++) {
            PlatformUser u = user(PlatformRole.PLATFORM_STAFF, "Bulk", "Np" + tag);
            if (i % 3 == 0) {
                as(admin, () -> users.assignRole(u.getId(), roleId("PLATFORM_ADMIN"), null));
            }
        }
        MockHttpSession web = webLogin(admin);
        Statistics stats = masterEmf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            statementsForList(stats, web, tag, 10); // warm-up: the first request loads per-session data once
            long small = statementsForList(stats, web, tag, 10);
            long large = statementsForList(stats, web, tag, 20);
            assertThat(large).as("statements for 20 rows vs 10 rows").isEqualTo(small);
        } finally {
            stats.setStatisticsEnabled(false);
        }
    }

    // ================================================================== creation

    @Test
    @DisplayName("Create through the page: BCrypt hash only, temporary password shown once and usable, audited; duplicate refused")
    void createAccount() throws Exception {
        MockHttpSession web = webLogin(admin);
        String email = "new-" + shortId() + "@users.test";
        MvcResult r = mvc.perform(post("/app/users").with(csrf()).session(web).param("firstName", "Neha").param("lastName", "Kapoor")
                .param("email", email.toUpperCase()).param("phone", "+91 98000 00000").param("accountType", "PLATFORM_STAFF")
                .param("password", "chosen-by-browser").param("status", "ACTIVE")).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(302);
        var creds = (com.vidya.web.app.users.UserWebController.NewCredentials) r.getFlashMap().get("newCredentials");
        assertThat(creds.email()).isEqualTo(email);

        PlatformUser created = userRepository.findByEmailIgnoreCase(email).orElseThrow();
        assertThat(created.getPlatformRole()).isEqualTo(PlatformRole.PLATFORM_STAFF);
        assertThat(created.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(created.getPasswordHash()).startsWith("$2").doesNotContain(creds.temporaryPassword())
                .isNotEqualTo("chosen-by-browser");
        assertThat(passwordEncoder.matches(creds.temporaryPassword(), created.getPasswordHash())).isTrue();
        assertThat(passwordEncoder.matches("chosen-by-browser", created.getPasswordHash())).isFalse();
        assertThat(r.getResponse().getRedirectedUrl()).isEqualTo("/app/users/" + created.getUserCode())
                .doesNotContain(creds.temporaryPassword());
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'PLATFORM_USER' AND entity_id = '"
                + created.getId() + "' AND action = 'CREATE'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'PLATFORM_USER' AND entity_id = '"
                + created.getId() + "' AND CAST(new_value AS TEXT) LIKE '%" + creds.temporaryPassword() + "%'")).isZero();

        // Shown on the next page view only.
        assertThat(page(web, "/app/users/" + created.getUserCode())).contains(creds.temporaryPassword());
        assertThat(page(web, "/app/users/" + created.getUserCode())).doesNotContain(creds.temporaryPassword());

        // The new account can sign in with the temporary password.
        MvcResult login = mvc.perform(post("/login").with(csrf()).param("email", email).param("password", creds.temporaryPassword())).andReturn();
        assertThat(login.getResponse().getRedirectedUrl()).isEqualTo("/app");

        // Duplicate e-mail (any case) is refused.
        assertThatThrownBy(() -> as(admin, () -> users.create(new UserManagementViews.CreateCommand("X", "Y", email.toUpperCase(),
                null, PlatformRole.PLATFORM_STAFF)))).isInstanceOf(DuplicateResourceException.class);
        assertThat(count("SELECT COUNT(*) FROM platform_user WHERE LOWER(email) = '" + email + "'")).isEqualTo(1);
    }

    @Test
    @DisplayName("Create: invalid fields, school types and Super Admin by a non-super user are refused; nothing saved")
    void createRefusals() {
        long before = count("SELECT COUNT(*) FROM platform_user");
        assertThatThrownBy(() -> as(admin, () -> users.create(cmd("bad-email", PlatformRole.PLATFORM_STAFF))))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> as(admin, () -> users.create(new UserManagementViews.CreateCommand(" ", "Y",
                "a-" + shortId() + "@users.test", null, PlatformRole.PLATFORM_STAFF)))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> as(admin, () -> users.create(new UserManagementViews.CreateCommand("A", "Y",
                "a-" + shortId() + "@users.test", "12", PlatformRole.PLATFORM_STAFF)))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> as(admin, () -> users.create(cmd("t-" + shortId() + "@users.test", PlatformRole.SCHOOL_OWNER))))
                .isInstanceOf(BusinessException.class);
        assertThat(as(admin, () -> users.creatableTypes())).doesNotContain(PlatformRole.PLATFORM_SUPER_ADMIN);
        assertThatThrownBy(() -> as(admin, () -> users.create(cmd("s-" + shortId() + "@users.test", PlatformRole.PLATFORM_SUPER_ADMIN))))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(count("SELECT COUNT(*) FROM platform_user")).isEqualTo(before);

        // A super user may create a Super Admin.
        PlatformUser root = user(PlatformRole.PLATFORM_SUPER_ADMIN);
        var created = as(root, () -> users.create(cmd("s-" + shortId() + "@users.test", PlatformRole.PLATFORM_SUPER_ADMIN)));
        assertThat(userRepository.findByEmailIgnoreCase(created.email()).orElseThrow().getPlatformRole())
                .isEqualTo(PlatformRole.PLATFORM_SUPER_ADMIN);

        // Staff with USER_CREATE granted cannot create an account type whose permissions they do not hold.
        PlatformUser staff = user(PlatformRole.PLATFORM_STAFF);
        override(staff, "USER_READ", "GRANT");
        override(staff, "USER_CREATE", "GRANT");
        assertThat(as(staff, () -> users.creatableTypes())).containsExactly(PlatformRole.PLATFORM_STAFF);
        assertThatThrownBy(() -> as(staff, () -> users.create(cmd("p-" + shortId() + "@users.test", PlatformRole.PLATFORM_ADMIN))))
                .isInstanceOf(AccessDeniedException.class);
    }

    // ================================================================== profile

    @Test
    @DisplayName("Profile: valid update saved and audited; invalid, duplicate, stale and own-account changes refused; e-mail change signs out")
    void profileUpdate() throws Exception {
        PlatformUser target = user(PlatformRole.PLATFORM_STAFF);
        PlatformUser other = user(PlatformRole.PLATFORM_STAFF);
        String targetToken = token(target);
        long version = version(target);

        as(admin, () -> { users.updateProfile(target.getId(), new UserManagementViews.ProfileCommand("Riya", "Sen",
                target.getEmail(), "+919811111111", version)); return null; });
        PlatformUser saved = userRepository.findById(target.getId()).orElseThrow();
        assertThat(saved.getFirstName()).isEqualTo("Riya");
        assertThat(saved.getPlatformRole()).isEqualTo(PlatformRole.PLATFORM_STAFF);
        assertThat(status(get("/api/v1/auth/me"), targetToken)).isEqualTo(200); // same e-mail: sessions kept

        assertThatThrownBy(() -> as(admin, () -> { users.updateProfile(target.getId(), new UserManagementViews.ProfileCommand(
                "Riya", "Sen", target.getEmail(), null, version)); return null; }))
                .isInstanceOf(org.springframework.dao.OptimisticLockingFailureException.class);
        long v2 = version(target);
        assertThatThrownBy(() -> as(admin, () -> { users.updateProfile(target.getId(), new UserManagementViews.ProfileCommand(
                "", "Sen", target.getEmail(), null, v2)); return null; })).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> as(admin, () -> { users.updateProfile(target.getId(), new UserManagementViews.ProfileCommand(
                "Riya", "Sen", other.getEmail().toUpperCase(), null, v2)); return null; })).isInstanceOf(DuplicateResourceException.class);
        assertThatThrownBy(() -> as(admin, () -> { users.updateProfile(admin.getId(), new UserManagementViews.ProfileCommand(
                "Me", "Myself", admin.getEmail(), null, version(admin))); return null; })).isInstanceOf(AccessDeniedException.class);

        // E-mail change ends the account's sessions at once.
        String newEmail = "moved-" + shortId() + "@users.test";
        as(admin, () -> { users.updateProfile(target.getId(), new UserManagementViews.ProfileCommand("Riya", "Sen",
                newEmail, null, v2)); return null; });
        assertThat(status(get("/api/v1/auth/me"), targetToken)).isEqualTo(401);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'PLATFORM_USER' AND entity_id = '"
                + target.getId() + "' AND action = 'UPDATE'")).isEqualTo(2);
    }

    // ================================================================== account status

    @Test
    @DisplayName("Account lifecycle: suspend, activate, deactivate, lock, unlock; sessions end; viewing the page restores nothing")
    void accountLifecycle() throws Exception {
        PlatformUser target = user(PlatformRole.PLATFORM_STAFF);
        MockHttpSession targetWeb = webLogin(target);
        String targetToken = token(target);
        MockHttpSession web = webLogin(admin);
        String path = "/app/users/" + target.getUserCode();
        assertThat(status(get("/api/v1/auth/me"), targetToken)).isEqualTo(200);

        // Suspend through the page: both the web session and the JWT stop working immediately.
        assertThat(flash(post(path + "/account").with(csrf()).session(web).param("action", "SUSPEND").param("reason", "Review")
                .param("userId", admin.getId().toString()))).containsKey("flashSuccess");
        assertThat(statusOf(target)).isEqualTo(UserStatus.SUSPENDED);
        assertThat(mvc.perform(get("/app").session(targetWeb)).andReturn().getResponse().getRedirectedUrl()).startsWith("/login");
        assertThat(status(get("/api/v1/auth/me"), targetToken)).isEqualTo(401);
        assertThat(count("SELECT COUNT(*) FROM user_session WHERE user_id = '" + target.getId() + "' AND status = 'ACTIVE'")).isZero();
        assertThat(loginRedirect(target)).isNotEqualTo("/app");

        // Opening the profile and every tab changes nothing.
        for (String tab : List.of("", "?tab=access", "?tab=sessions", "?tab=activity")) {
            page(web, path + tab);
        }
        assertThat(statusOf(target)).isEqualTo(UserStatus.SUSPENDED);
        assertThat(loginRedirect(target)).isNotEqualTo("/app");

        // Not applicable actions are refused (no arbitrary transitions).
        assertThat(flash(post(path + "/account").with(csrf()).session(web).param("action", "SUSPEND").param("reason", "Again")))
                .containsKey("flashError");
        assertThatThrownBy(() -> as(admin, () -> users.changeAccount(target.getId(), AccountAction.LOCK, "x", Duration.ofHours(1))))
                .isInstanceOf(com.vidya.common.exception.InvalidStateTransitionException.class);

        // Activate → can sign in again.
        assertThat(flash(post(path + "/account").with(csrf()).session(web).param("action", "ACTIVATE"))).containsKey("flashSuccess");
        assertThat(statusOf(target)).isEqualTo(UserStatus.ACTIVE);
        assertThat(loginRedirect(target)).isEqualTo("/app");

        // Lock for a fixed time → refused at sign-in, sessions ended; unlock resets the counter.
        String t2 = token(target);
        write("UPDATE platform_user SET failed_login_attempts = 3 WHERE id = ?", target.getId());
        assertThat(flash(post(path + "/account").with(csrf()).session(web).param("action", "LOCK").param("reason", "Investigation")
                .param("lockFor", "PT24H"))).containsKey("flashSuccess");
        Instant lockedUntil = jdbc.queryForObject("SELECT locked_until FROM platform_user WHERE id = ?", java.sql.Timestamp.class,
                target.getId()).toInstant();
        assertThat(lockedUntil).isBetween(Instant.now().plus(Duration.ofHours(23)), Instant.now().plus(Duration.ofHours(25)));
        assertThat(status(get("/api/v1/auth/me"), t2)).isEqualTo(401);
        assertThat(loginRedirect(target)).isNotEqualTo("/app");
        assertThat(flash(post(path + "/account").with(csrf()).session(web).param("action", "UNLOCK"))).containsKey("flashSuccess");
        assertThat(jdbc.queryForObject("SELECT failed_login_attempts FROM platform_user WHERE id = ?", Integer.class, target.getId())).isZero();
        assertThat(loginRedirect(target)).isEqualTo("/app");

        // Deactivate.
        assertThat(flash(post(path + "/account").with(csrf()).session(web).param("action", "DEACTIVATE").param("reason", "Left"))).containsKey("flashSuccess");
        assertThat(statusOf(target)).isEqualTo(UserStatus.INACTIVE);
        assertThat(loginRedirect(target)).isNotEqualTo("/app");

        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'PLATFORM_USER' AND entity_id = '" + target.getId()
                + "' AND action = 'STATUS_CHANGE'")).isEqualTo(5);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'PLATFORM_USER' AND entity_id = '" + target.getId()
                + "' AND action = 'STATUS_CHANGE' AND performed_by = '" + admin.getId() + "'")).isEqualTo(5);
    }

    @Test
    @DisplayName("Account: a platform admin cannot change a Super Admin, their own account, or a school account")
    void accountProtection() throws Exception {
        PlatformUser root = user(PlatformRole.PLATFORM_SUPER_ADMIN);
        PlatformUser staffWithSuper = user(PlatformRole.PLATFORM_STAFF);
        PlatformUser root2 = user(PlatformRole.PLATFORM_SUPER_ADMIN);
        as(root2, () -> users.assignRole(staffWithSuper.getId(), roleId("PLATFORM_SUPER_ADMIN"), null));
        PlatformUser teacher = user(PlatformRole.TEACHER);

        assertThatThrownBy(() -> as(admin, () -> users.changeAccount(root.getId(), AccountAction.SUSPEND, "x", null)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> as(admin, () -> users.changeAccount(staffWithSuper.getId(), AccountAction.SUSPEND, "x", null)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> as(admin, () -> users.changeAccount(admin.getId(), AccountAction.DEACTIVATE, "x", null)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> as(admin, () -> users.changeAccount(teacher.getId(), AccountAction.SUSPEND, "x", null)))
                .isInstanceOf(com.vidya.common.exception.ResourceNotFoundException.class);
        assertThat(as(admin, () -> users.findByCode(teacher.getUserCode()))).isEmpty();
        assertThat(statusOf(root)).isEqualTo(UserStatus.ACTIVE);
        assertThat(statusOf(teacher)).isEqualTo(UserStatus.ACTIVE);

        MockHttpSession web = webLogin(admin);
        assertThat(mvc.perform(get("/app/users/" + teacher.getUserCode()).session(web)).andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(page(web, "/app/users/" + root.getUserCode())).contains("data-field=\"restriction\"")
                .doesNotContain("data-action=\"SUSPEND\"");
        assertThat(flash(post("/app/users/" + root.getUserCode() + "/account").with(csrf()).session(web)
                .param("action", "SUSPEND").param("reason", "x"))).containsKey("flashError");
        assertThat(statusOf(root)).isEqualTo(UserStatus.ACTIVE);
    }

    @Test
    @DisplayName("Last usable Super Admin: deactivating, suspending, locking or revoking the role is refused, also under concurrency")
    void lastSuperAdmin() throws Exception {
        PlatformUser x = user(PlatformRole.PLATFORM_SUPER_ADMIN);
        PlatformUser y = user(PlatformRole.PLATFORM_SUPER_ADMIN);
        // Make every other super user unusable for the duration of this test (all created by tests or bootstrap in this container).
        List<UUID> parked = jdbc.queryForList("SELECT id FROM platform_user WHERE status = 'ACTIVE' AND id NOT IN (?, ?) AND ("
                + "platform_role = 'PLATFORM_SUPER_ADMIN' OR id IN (SELECT a.user_id FROM user_role_assignment a "
                + "JOIN access_role r ON r.id = a.role_id WHERE r.grants_all_permissions))", UUID.class, x.getId(), y.getId());
        parked.forEach(id -> write("UPDATE platform_user SET status = 'INACTIVE' WHERE id = ?", id));
        assertThat(userRepository.countUsableSuperUsersExcept(x.getId())).isEqualTo(1); // only y
        try {
            // Two usable Super Admins deactivate each other at the same moment: exactly one change succeeds.
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<Object> f1 = pool.submit(() -> { start.await(); return attempt(x, y); });
                Future<Object> f2 = pool.submit(() -> { start.await(); return attempt(y, x); });
                start.countDown();
                List<Object> results = new ArrayList<>(List.of(f1.get(60, TimeUnit.SECONDS), f2.get(60, TimeUnit.SECONDS)));
                assertThat(results).filteredOn(o -> o instanceof Integer).hasSize(1);
                assertThat(results).filteredOn(o -> o instanceof BusinessException).hasSize(1);
            } finally {
                pool.shutdownNow();
            }
            long usable = count("SELECT COUNT(*) FROM platform_user WHERE id IN ('" + x.getId() + "', '" + y.getId()
                    + "') AND status = 'ACTIVE'");
            assertThat(usable).isEqualTo(1);
            PlatformUser last = statusOf(x) == UserStatus.ACTIVE ? x : y;
            PlatformUser gone = last == x ? y : x;

            // The remaining one cannot be suspended or locked by the other (deactivated) super user either.
            for (AccountAction a : List.of(AccountAction.SUSPEND, AccountAction.DEACTIVATE, AccountAction.LOCK)) {
                assertThatThrownBy(() -> as(gone, () -> users.changeAccount(last.getId(), a, "x", Duration.ofHours(1))))
                        .as(a.name()).isInstanceOf(BusinessException.class).hasMessageContaining("last usable Super Admin");
            }
            assertThat(statusOf(last)).isEqualTo(UserStatus.ACTIVE);

            // Super user by assignment: revoking the role from the last usable one is refused.
            PlatformUser staff = user(PlatformRole.PLATFORM_STAFF);
            as(last, () -> users.assignRole(staff.getId(), roleId("PLATFORM_SUPER_ADMIN"), null));
            UUID assignment = jdbc.queryForObject("SELECT a.id FROM user_role_assignment a JOIN access_role r ON r.id = a.role_id "
                    + "WHERE a.user_id = ? AND r.role_code = 'PLATFORM_SUPER_ADMIN'", UUID.class, staff.getId());
            write("UPDATE platform_user SET status = 'INACTIVE' WHERE id = ?", last.getId());
            effectiveAccessService.evict(last.getId());
            assertThatThrownBy(() -> as(gone, () -> users.revokeRole(staff.getId(), assignment)))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("last usable Super Admin");
            assertThat(count("SELECT COUNT(*) FROM user_role_assignment WHERE id = '" + assignment + "'")).isEqualTo(1);
            write("UPDATE platform_user SET status = 'ACTIVE' WHERE id = ?", last.getId());
            effectiveAccessService.evict(last.getId());

            // A platform admin cannot remove the super-user role at all.
            assertThatThrownBy(() -> as(admin, () -> users.revokeRole(staff.getId(), assignment)))
                    .isInstanceOf(AccessDeniedException.class);
        } finally {
            parked.forEach(id -> write("UPDATE platform_user SET status = 'ACTIVE' WHERE id = ?", id));
        }
    }

    private Object attempt(PlatformUser actor, PlatformUser target) {
        try {
            return as(actor, () -> users.changeAccount(target.getId(), AccountAction.DEACTIVATE, "Concurrent test", null));
        } catch (RuntimeException ex) {
            return ex;
        }
    }

    // ================================================================== roles

    @Test
    @DisplayName("Roles: assign and revoke audited; no escalation; DENY blocks, GRANT opens, staff cannot grant themselves")
    void roles() throws Exception {
        PlatformUser target = user(PlatformRole.PLATFORM_STAFF);
        UUID adminRole = roleId("PLATFORM_ADMIN");
        UUID superRole = roleId("PLATFORM_SUPER_ADMIN");

        var options = as(admin, () -> users.assignableRoles(target.getId()));
        assertThat(options).extracting(UserManagementViews.RoleOption::code).contains("PLATFORM_ADMIN")
                .doesNotContain("PLATFORM_SUPER_ADMIN", "PLATFORM_STAFF", "SCHOOL_OWNER", "TEACHER");

        // Escalation: a platform admin cannot hand out the super-user role; forged / school role ids refused.
        assertThatThrownBy(() -> as(admin, () -> users.assignRole(target.getId(), superRole, null))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> as(admin, () -> users.assignRole(target.getId(), roleId("SCHOOL_OWNER"), null))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> as(admin, () -> users.assignRole(target.getId(), UUID.randomUUID(), null))).isInstanceOf(BusinessException.class);

        // Assign through the page (CSRF + forged extra fields ignored), effective at once, audited.
        MockHttpSession web = webLogin(admin);
        String path = "/app/users/" + target.getUserCode();
        assertThat(flash(post(path + "/roles").with(csrf()).session(web).param("roleId", adminRole.toString())
                .param("permissionCode", "PLATFORM_SUPER_ADMIN").param("userId", admin.getId().toString()))).containsKey("flashSuccess");
        assertThat(effectiveAccessService.resolveFresh(userRepository.findById(target.getId()).orElseThrow()).permissions())
                .contains("USER_CREATE");
        assertThat(page(web, path + "?tab=access")).contains("data-role=\"PLATFORM_ADMIN\"", "USER_CREATE");
        UUID assignment = jdbc.queryForObject("SELECT id FROM user_role_assignment WHERE user_id = ? AND role_id = ?", UUID.class,
                target.getId(), adminRole);

        // Revoke: a forged assignment id of another account is not found; the right one is revoked.
        PlatformUser other = user(PlatformRole.PLATFORM_STAFF);
        as(admin, () -> users.assignRole(other.getId(), adminRole, null));
        UUID otherAssignment = jdbc.queryForObject("SELECT id FROM user_role_assignment WHERE user_id = ?", UUID.class, other.getId());
        assertThat(flash(post(path + "/roles/" + otherAssignment + "/revoke").with(csrf()).session(web))).containsKey("flashError");
        assertThat(count("SELECT COUNT(*) FROM user_role_assignment WHERE id = '" + otherAssignment + "'")).isEqualTo(1);
        assertThat(flash(post(path + "/roles/" + assignment + "/revoke").with(csrf()).session(web))).containsKey("flashSuccess");
        assertThat(count("SELECT COUNT(*) FROM user_role_assignment WHERE id = '" + assignment + "'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'PLATFORM_USER' AND entity_id = '" + target.getId()
                + "' AND (CAST(new_value AS TEXT) LIKE '%roleAssigned%' OR CAST(new_value AS TEXT) LIKE '%roleRevoked%')")).isEqualTo(2);

        // DENY: an admin denied one permission of PLATFORM_ADMIN can no longer grant that role.
        PlatformUser deniedAdmin = user(PlatformRole.PLATFORM_ADMIN);
        override(deniedAdmin, "AUDIT_READ", "DENY");
        assertThat(as(deniedAdmin, () -> users.assignableRoles(target.getId()))).extracting(UserManagementViews.RoleOption::code)
                .doesNotContain("PLATFORM_ADMIN");
        assertThatThrownBy(() -> as(deniedAdmin, () -> users.assignRole(target.getId(), adminRole, null))).isInstanceOf(BusinessException.class);
        // DENY on the module permission closes the page.
        PlatformUser noUsers = user(PlatformRole.PLATFORM_ADMIN);
        override(noUsers, "USER_READ", "DENY");
        assertThat(mvc.perform(get("/app/users").session(webLogin(noUsers))).andReturn().getResponse().getStatus()).isEqualTo(403);

        // GRANT: staff granted the module permissions can open it but cannot escalate anyone, themselves included.
        PlatformUser staff = user(PlatformRole.PLATFORM_STAFF);
        override(staff, "USER_READ", "GRANT");
        override(staff, "ACCESS_CONTROL_READ", "GRANT");
        override(staff, "ACCESS_CONTROL_MANAGE", "GRANT");
        MockHttpSession staffWeb = webLogin(staff);
        assertThat(mvc.perform(get("/app/users").session(staffWeb)).andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(as(staff, () -> users.assignableRoles(target.getId()))).extracting(UserManagementViews.RoleOption::code)
                .doesNotContain("PLATFORM_ADMIN", "PLATFORM_SUPER_ADMIN");
        assertThatThrownBy(() -> as(staff, () -> users.assignRole(target.getId(), adminRole, null))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> as(staff, () -> users.assignRole(staff.getId(), adminRole, null))).isInstanceOf(AccessDeniedException.class);
        assertThat(flash(post("/app/users/" + staff.getUserCode() + "/roles").with(csrf()).session(staffWeb)
                .param("roleId", adminRole.toString()))).containsKey("flashError");
        assertThat(count("SELECT COUNT(*) FROM user_role_assignment WHERE user_id IN ('" + staff.getId() + "', '" + target.getId() + "')")).isZero();
        // Without USER_UPDATE the account actions are 403 for this staff member.
        assertThat(mvc.perform(post("/app/users/" + target.getUserCode() + "/account").with(csrf()).session(staffWeb)
                .param("action", "SUSPEND").param("reason", "x")).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(statusOf(target)).isEqualTo(UserStatus.ACTIVE);
    }

    // ================================================================== sessions

    @Test
    @DisplayName("Sessions: listed without secrets; revoking one stops that session at once; another account's session id is refused")
    void sessions() throws Exception {
        PlatformUser target = user(PlatformRole.PLATFORM_STAFF);
        MockHttpSession targetWeb = webLogin(target);
        String targetToken = token(target);
        PlatformUser other = user(PlatformRole.PLATFORM_STAFF);
        String otherToken = token(other);
        UUID otherSession = jwtTokenProvider.getSessionIdFromToken(otherToken);
        mvc.perform(post("/login").with(csrf()).param("email", target.getEmail()).param("password", "wrong-password"));

        MockHttpSession web = webLogin(admin);
        String path = "/app/users/" + target.getUserCode();
        String html = page(web, path + "?tab=sessions");
        assertThat(html).contains("data-session-state=\"active\"", "data-login-event=\"LOGIN_FAILED\"", "data-login-event=\"LOGIN_SUCCESS\"")
                .doesNotContain(passwordHash).doesNotContain(targetToken);

        // A session id of another account is refused and that session keeps working.
        assertThat(flash(post(path + "/sessions/" + otherSession + "/revoke").with(csrf()).session(web))).containsKey("flashError");
        assertThat(status(get("/api/v1/auth/me"), otherToken)).isEqualTo(200);

        // Revoke the JWT's session only: it is rejected at once, the web session keeps working.
        UUID jwtSession = jwtTokenProvider.getSessionIdFromToken(targetToken);
        assertThat(flash(post(path + "/sessions/" + jwtSession + "/revoke").with(csrf()).session(web))).containsKey("flashSuccess");
        assertThat(status(get("/api/v1/auth/me"), targetToken)).isEqualTo(401);
        assertThat(mvc.perform(get("/app").session(targetWeb)).andReturn().getResponse().getStatus()).isEqualTo(200);

        // Sign out everywhere: the web session is rejected on its next request.
        assertThat(flash(post(path + "/sessions/revoke-all").with(csrf()).session(web))).containsKey("flashSuccess");
        assertThat(mvc.perform(get("/app").session(targetWeb)).andReturn().getResponse().getRedirectedUrl()).startsWith("/login");
        assertThat(count("SELECT COUNT(*) FROM user_session WHERE user_id = '" + target.getId() + "' AND status = 'ACTIVE'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM user_session WHERE user_id = '" + target.getId() + "' AND end_reason = 'REVOKED_BY_ADMIN'"))
                .isGreaterThanOrEqualTo(2);
        assertThat(statusOf(target)).isEqualTo(UserStatus.ACTIVE); // the account itself is unchanged
        assertThat(loginRedirect(target)).isEqualTo("/app");
    }

    // ================================================================== access by account type

    @Test
    @DisplayName("Access: anonymous, school owner, principal, teacher, parent and student are refused; JWT callers cannot use the pages")
    void accessDenied() throws Exception {
        PlatformUser target = user(PlatformRole.PLATFORM_STAFF);
        assertThat(mvc.perform(get("/app/users")).andReturn().getResponse().getRedirectedUrl()).isEqualTo("/login");
        for (PlatformRole role : List.of(PlatformRole.SCHOOL_OWNER, PlatformRole.PRINCIPAL, PlatformRole.TEACHER,
                PlatformRole.PARENT, PlatformRole.STUDENT)) {
            PlatformUser u = user(role);
            String bearer = token(u);
            assertThat(status(get("/app/users"), bearer)).as(role.name()).isNotEqualTo(200);
            assertThatThrownBy(() -> as(u, () -> users.overview())).as(role.name()).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> as(u, () -> users.changeAccount(target.getId(), AccountAction.SUSPEND, "x", null)))
                    .as(role.name()).isInstanceOf(AccessDeniedException.class);
        }
        assertThat(statusOf(target)).isEqualTo(UserStatus.ACTIVE);
    }

    // ================================================================== fixtures

    private long statementsForList(Statistics stats, MockHttpSession web, String tag, int size) throws Exception {
        stats.clear();
        MvcResult r = mvc.perform(get("/app/users").param("q", "np" + tag).param("size", String.valueOf(size))
                .session(web)).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        long rows = r.getResponse().getContentAsString().split("data-user=\"", -1).length - 1;
        assertThat(rows).isEqualTo(size); // full pages: both requests also run the count query
        return stats.getPrepareStatementCount();
    }

    private static UserManagementViews.SearchCriteria criteria(String q, Set<PlatformRole> types, Set<UserStatus> statuses,
                                                              String role, UserManagementViews.LockFilter lock) {
        return new UserManagementViews.SearchCriteria(q, types, statuses, role, lock);
    }

    private static UserManagementViews.CreateCommand cmd(String email, PlatformRole type) {
        return new UserManagementViews.CreateCommand("Test", "Person", email, null, type);
    }

    private UUID roleId(String code) {
        return jdbc.queryForObject("SELECT id FROM access_role WHERE role_code = ? AND school_id IS NULL", UUID.class, code);
    }

    private long version(PlatformUser u) {
        return jdbc.queryForObject("SELECT version FROM platform_user WHERE id = ?", Long.class, u.getId());
    }

    private UserStatus statusOf(PlatformUser u) {
        return UserStatus.valueOf(jdbc.queryForObject("SELECT status FROM platform_user WHERE id = ?", String.class, u.getId()));
    }

    private String loginRedirect(PlatformUser u) throws Exception {
        return mvc.perform(post("/login").with(csrf()).param("email", u.getEmail()).param("password", PASSWORD))
                .andReturn().getResponse().getRedirectedUrl();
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
        return user(role, "Test", role.name());
    }

    private PlatformUser user(PlatformRole role, String first, String last) {
        String id = shortId();
        UUID schoolId = role.getScope().isSchoolBound() ? school() : null;
        PlatformUser user = new PlatformUser("USR-UM-" + id.toUpperCase(), role.name().toLowerCase() + "-" + id + "@users.test",
                passwordHash, first, last, "+919800000000", role, schoolId);
        return userRepository.save(user);
    }

    private UUID school() {
        UUID id = UUID.randomUUID();
        String code = "UMSCH" + id.toString().substring(0, 8).toUpperCase();
        tx.executeWithoutResult(s -> jdbc.update(
                "INSERT INTO school (id, school_code, school_name, email, status) VALUES (?, ?, ?, ?, 'ACTIVE')",
                id, code, "User Management School " + code, code.toLowerCase() + "@school.test"));
        return id;
    }

    private void override(PlatformUser user, String permissionCode, String effect) {
        tx.executeWithoutResult(s -> jdbc.update(
                "INSERT INTO user_permission_override (user_id, permission_id, effect, reason) "
                        + "SELECT ?, id, ?, 'Step 3.5 test' FROM access_permission WHERE permission_code = ?",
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

    /** The master pool does not auto-commit: direct writes run in their own committed transaction. */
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
