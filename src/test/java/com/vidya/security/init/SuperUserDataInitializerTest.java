package com.vidya.security.init;

import com.vidya.master.audit.repository.AuditLogRepository;
import com.vidya.security.dto.AuthResponse;
import com.vidya.security.dto.LoginRequest;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.init.SuperUserDataInitializer.BootstrapResult;
import com.vidya.security.init.SuperUserDataInitializer.DetectionReport;
import com.vidya.security.repository.PlatformUserRepository;
import com.vidya.security.repository.SuperAdminBootstrapQueries;
import com.vidya.security.service.AuthService;
import com.vidya.security.session.service.ClientInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 2.1 / 2.1.1: security regression tests for {@link SuperUserDataInitializer}.
 *
 * <p>Runs the full application against a real PostgreSQL container, so the master migrations
 * (including the V18/V22 seed accounts and their published hash), BCrypt, the access-control tables
 * and the advisory lock are all real. The application context itself starts with the bootstrap flag
 * at its default (off): that startup IS the "normal startup" being verified.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class SuperUserDataInitializerTest {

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
        r.add("vidya.security.jwt.secret", () -> "task-2-1-integration-test-secret-key-at-least-256-bits-long!!");
    }

    /** Test-only accounts end with this domain so they can be cleaned up safely. */
    private static final String TEST_DOMAIN = "@bootstrap-test.local";
    private static final String STRONG_PASSWORD = "Str0ng!Bootstrap#Pw";
    private static final String KNOWN = SuperUserDataInitializer.KNOWN_SEED_PASSWORD;
    private static final String DEFAULT_LOCATIONS = "classpath:db/migration/master";
    private static final Pattern BCRYPT = Pattern.compile("\\$2[aby]\\$\\d{2}\\$[A-Za-z0-9./]{53}");

    /** Role each seeded account has in migrations V18/V22. */
    private static final Map<String, PlatformRole> SEED_ROLES = Map.of(
            "superuser@vidya.io", PlatformRole.PLATFORM_SUPER_ADMIN,
            "admin@vidya.io", PlatformRole.PLATFORM_SUPER_ADMIN,
            "agency.lead@edupartners.org", PlatformRole.COMMUNITY_ADMIN,
            "agent.rahul@edupartners.org", PlatformRole.FIELD_AGENT);

    @Autowired private SuperUserDataInitializer startupInitializer;
    @Autowired private PlatformUserRepository userRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private SuperAdminBootstrapQueries bootstrapQueries;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private AuthService authService;
    @Autowired private Environment environment;
    @Autowired @Qualifier("masterTransactionManager") private PlatformTransactionManager masterTx;
    @Autowired @Qualifier("masterDataSource") private DataSource masterDataSource;

    private JdbcTemplate jdbc;
    private TransactionTemplate tx;

    @BeforeEach
    void resetToMigrationBaseline() throws Exception {
        jdbc = new JdbcTemplate(masterDataSource);
        tx = new TransactionTemplate(masterTx);
        String seedHash = seedHashFromMigration();
        tx.executeWithoutResult(s -> {
            String testUsers = "SELECT id FROM platform_user WHERE email LIKE '%" + TEST_DOMAIN + "'";
            jdbc.update("DELETE FROM user_role_assignment WHERE user_id IN (" + testUsers + ")");
            jdbc.update("DELETE FROM refresh_token WHERE user_id IN (" + testUsers + ")");
            jdbc.update("DELETE FROM login_history WHERE user_id IN (" + testUsers + ")");
            jdbc.update("DELETE FROM user_session WHERE user_id IN (" + testUsers + ")");
            jdbc.update("DELETE FROM platform_user WHERE email LIKE '%" + TEST_DOMAIN + "'");
            jdbc.update("DELETE FROM audit_log WHERE entity_type = ?", SuperUserDataInitializer.BOOTSTRAP_MARKER_TYPE);
            // Seed accounts back to exactly what V18/V22 created (found by their fixed ids)
            SuperUserDataInitializer.SEEDED_ACCOUNTS.forEach((email, id) -> jdbc.update(
                    "UPDATE platform_user SET email = ?, password_hash = ?, platform_role = ?, status = 'ACTIVE', "
                            + "failed_login_attempts = 0, locked_until = NULL WHERE id = ?",
                    email, seedHash, SEED_ROLES.get(email).name(), id));
            jdbc.update("UPDATE access_role SET grants_all_permissions = (role_code = 'PLATFORM_SUPER_ADMIN') "
                    + "WHERE school_id IS NULL AND scope = 'PLATFORM'");
        });
    }

    // =====================================================================================
    // Normal startup never touches existing accounts
    // =====================================================================================

    @Test
    @DisplayName("Bootstrap is OFF by default and normal startup created no extra Super Admin")
    void bootstrapOffByDefault() {
        assertThat(environment.getProperty("vidya.bootstrap.super-admin.enabled", Boolean.class)).isFalse();
        assertThat(environment.getProperty("vidya.bootstrap.super-admin.email")).isEmpty();
        assertThat(environment.getProperty("vidya.bootstrap.super-admin.password")).isEmpty();

        startupInitializer.run(new DefaultApplicationArguments());

        assertThat(superAdminEmails()).containsExactlyInAnyOrder("superuser@vidya.io", "admin@vidya.io");
        assertThat(markerCount()).isZero();
    }

    @Test
    @DisplayName("Changed passwords of admin and superuser stay unchanged after startup")
    void changedPasswordsStayUnchanged() {
        setPassword("admin@vidya.io", "Admin-Rotated#2026");
        setPassword("superuser@vidya.io", "Super-Rotated#2026");
        Map<String, Snapshot> before = snapshotSeeds();

        startupInitializer.run(new DefaultApplicationArguments());

        assertThat(snapshotSeeds()).isEqualTo(before);
        assertThat(passwordEncoder.matches(KNOWN, user("admin@vidya.io").getPasswordHash())).isFalse();
        assertThat(passwordEncoder.matches(KNOWN, user("superuser@vidya.io").getPasswordHash())).isFalse();
    }

    @Test
    @DisplayName("Disabled, locked and demoted administrators stay disabled, locked and demoted")
    void disabledLockedAndDemotedStayThatWay() {
        Instant lockedUntil = Instant.now().plusSeconds(3600);
        tx.executeWithoutResult(s -> {
            jdbc.update("UPDATE platform_user SET status = 'SUSPENDED' WHERE email = 'admin@vidya.io'");
            jdbc.update("UPDATE platform_user SET failed_login_attempts = 5, locked_until = ? WHERE email = 'superuser@vidya.io'",
                    Timestamp.from(lockedUntil));
            jdbc.update("UPDATE platform_user SET status = 'INACTIVE', platform_role = 'PLATFORM_STAFF' "
                    + "WHERE email = 'agency.lead@edupartners.org'");
            jdbc.update("UPDATE platform_user SET status = 'DELETED' WHERE email = 'agent.rahul@edupartners.org'");
        });
        Map<String, Snapshot> before = snapshotSeeds();

        startupInitializer.run(new DefaultApplicationArguments());

        assertThat(snapshotSeeds()).isEqualTo(before);
        assertThat(user("admin@vidya.io").getStatus()).isEqualTo(UserStatus.SUSPENDED);
        assertThat(user("superuser@vidya.io").isAccountLocked()).isTrue();
        assertThat(user("superuser@vidya.io").getFailedLoginAttempts()).isEqualTo(5);
        assertThat(user("agency.lead@edupartners.org").getPlatformRole()).isEqualTo(PlatformRole.PLATFORM_STAFF);
        assertThat(user("agent.rahul@edupartners.org").getStatus()).isEqualTo(UserStatus.DELETED);
    }

    @Test
    @DisplayName("Existing authentication still works: rotated password signs in, the default does not")
    void authenticationStillWorks() {
        setPassword("admin@vidya.io", "Admin-Rotated#2026");
        startupInitializer.run(new DefaultApplicationArguments());

        AuthResponse ok = authService.login(new LoginRequest("admin@vidya.io", "Admin-Rotated#2026"),
                ClientInfo.UNKNOWN, "task-2-1");
        assertThat(ok.getAccessToken()).isNotBlank();

        assertThatThrownBy(() -> authService.login(new LoginRequest("admin@vidya.io", KNOWN),
                ClientInfo.UNKNOWN, "task-2-1"))
                .hasMessageContaining("Invalid email or password");
    }

    // =====================================================================================
    // Detection of published credentials (read-only)
    // =====================================================================================

    @Test
    @DisplayName("Detection reports all four seeded accounts while they hold the published hash; nothing changes")
    void detectsAllFourSeededAccounts(CapturedOutput output) {
        Map<String, Snapshot> before = snapshotSeeds();

        DetectionReport report = startupInitializer.warnAboutKnownDefaultCredentials();

        assertThat(report.complete()).isTrue();
        assertThat(report.vulnerable()).hasSize(4)
                .allMatch(l -> l.endsWith("seeded account): still has the password hash published in migrations V18/V22"));
        assertThat(String.join(" ", report.vulnerable())).contains("superuser@vidya.io", "admin@vidya.io",
                "agency.lead@edupartners.org", "agent.rahul@edupartners.org");
        assertThat(snapshotSeeds()).isEqualTo(before);
        assertThat(output.getAll()).contains("[SECURITY] 4 account(s) still use PUBLICLY KNOWN credentials")
                .doesNotContain("check passed");
        assertNoSecretsIn(output);
    }

    @Test
    @DisplayName("Detection reports accounts that accept the old hardcoded password (what the old initializer set)")
    void detectsHardcodedPassword(CapturedOutput output) {
        setPassword("superuser@vidya.io", KNOWN);   // state left behind by the old initializer
        setPassword("admin@vidya.io", KNOWN);
        Map<String, Snapshot> before = snapshotSeeds();

        List<String> vulnerable = startupInitializer.warnAboutKnownDefaultCredentials().vulnerable();

        assertThat(vulnerable).hasSize(4).contains(
                "superuser@vidya.io (PLATFORM_SUPER_ADMIN, ACTIVE, seeded account): accepts the published default password",
                "admin@vidya.io (PLATFORM_SUPER_ADMIN, ACTIVE, seeded account): accepts the published default password");
        assertThat(snapshotSeeds()).isEqualTo(before);
        assertNoSecretsIn(output);
    }

    @Test
    @DisplayName("Detection stops reporting a rotated account; suspended ones are still reported")
    void detectionFollowsRotation() {
        setPassword("admin@vidya.io", "Admin-Rotated#2026");
        tx.executeWithoutResult(s ->
                jdbc.update("UPDATE platform_user SET status = 'SUSPENDED' WHERE email = 'agent.rahul@edupartners.org'"));

        List<String> vulnerable = startupInitializer.warnAboutKnownDefaultCredentials().vulnerable();

        assertThat(vulnerable).hasSize(3).noneMatch(l -> l.startsWith("admin@vidya.io"))
                .anyMatch(l -> l.startsWith("agent.rahul@edupartners.org (FIELD_AGENT, SUSPENDED, seeded account)"));
    }

    @Test
    @DisplayName("No warning once every seeded account was rotated")
    void noWarningWhenAllRotated(CapturedOutput output) {
        SEED_ROLES.keySet().forEach(email -> setPassword(email, "Rotated-" + email.length() + "#Pw2026"));

        DetectionReport report = startupInitializer.warnAboutKnownDefaultCredentials();

        assertThat(report.vulnerable()).isEmpty();
        assertThat(report.complete()).isTrue();
        assertThat(output.getAll()).contains("Default-credential check passed");
    }

    @Test
    @DisplayName("D3: a renamed seed account is still detected through its fixed seed id")
    void detectsRenamedSeedAccount() {
        UUID agentId = SuperUserDataInitializer.SEEDED_ACCOUNTS.get("agent.rahul@edupartners.org");
        tx.executeWithoutResult(s -> jdbc.update(
                "UPDATE platform_user SET email = 'renamed.field.agent@example.invalid' WHERE id = ?", agentId));
        Snapshot before = snapshotById(agentId);

        List<String> vulnerable = startupInitializer.warnAboutKnownDefaultCredentials().vulnerable();

        assertThat(vulnerable).contains("renamed.field.agent@example.invalid (FIELD_AGENT, ACTIVE, seeded account): "
                + "still has the password hash published in migrations V18/V22");
        assertThat(snapshotById(agentId)).isEqualTo(before);
    }

    @Test
    @DisplayName("D3: any other account carrying a copied published hash is detected and not modified")
    void detectsCopiedPublishedHash() throws Exception {
        String email = "copied.hash" + TEST_DOMAIN;
        PlatformUser copy = new PlatformUser("USR-T211-COPY", email, seedHashFromMigration(),
                "Copied", "Hash", null, PlatformRole.PLATFORM_ADMIN);
        tx.executeWithoutResult(s -> userRepository.save(copy));
        Snapshot before = Snapshot.of(user(email));

        List<String> vulnerable = startupInitializer.warnAboutKnownDefaultCredentials().vulnerable();

        assertThat(vulnerable).hasSize(5).contains(email + " (PLATFORM_ADMIN, ACTIVE, account USR-T211-COPY): "
                + "still has the password hash published in migrations V18/V22");
        assertThat(Snapshot.of(user(email))).isEqualTo(before);
    }

    // =====================================================================================
    // D2: published hashes come from the configured Flyway location; never "passed" if incomplete
    // =====================================================================================

    @Test
    @DisplayName("D2: unreadable migration location -> SECURITY CHECK INCOMPLETE, never 'passed', bootstrap refused")
    void incompleteCheckIsReportedAndBlocksBootstrap(CapturedOutput output) {
        SEED_ROLES.keySet().forEach(email -> setPassword(email, "Rotated-" + email.length() + "#Pw2026"));
        SuperUserDataInitializer broken = initializer("classpath:does/not/exist", true,
                "first.admin" + TEST_DOMAIN, STRONG_PASSWORD);

        DetectionReport report = broken.warnAboutKnownDefaultCredentials();

        assertThat(report.complete()).isFalse();
        assertThat(report.unreadable()).containsExactlyElementsOf(SuperUserDataInitializer.SEED_MIGRATION_FILES);
        assertThat(output.getAll()).contains("[SECURITY CHECK INCOMPLETE]").doesNotContain("check passed");

        assertThat(broken.bootstrapSuperAdmin()).isEqualTo(BootstrapResult.REFUSED_SECURITY_CHECK_INCOMPLETE);
        assertThat(userRepository.existsByEmailIgnoreCase("first.admin" + TEST_DOMAIN)).isFalse();
        assertThat(markerCount()).isZero();
        assertNoSecretsIn(output);
    }

    @Test
    @DisplayName("D2: one seed migration missing from a filesystem location is also incomplete")
    void oneMissingFileIsIncomplete(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("V18__seed_initial_master_data.sql"),
                new ClassPathResource("db/migration/master/V18__seed_initial_master_data.sql")
                        .getContentAsString(StandardCharsets.UTF_8));

        DetectionReport report = initializer("filesystem:" + dir, false, "", "").warnAboutKnownDefaultCredentials();

        assertThat(report.complete()).isFalse();
        assertThat(report.unreadable()).containsExactly("V22__seed_superuser_and_auto_role_support.sql");
        // V18's hash was still loaded, so the seeded accounts are still detected
        assertThat(report.vulnerable()).hasSize(4);
    }

    @Test
    @DisplayName("D2: a seed migration without any hash counts as unreadable")
    void fileWithoutHashIsIncomplete(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("V18__seed_initial_master_data.sql"), "-- emptied");
        Files.writeString(dir.resolve("V22__seed_superuser_and_auto_role_support.sql"), "-- emptied");

        assertThat(initializer("filesystem:" + dir, false, "", "").loadPublishedHashes().unreadable())
                .hasSize(2);
    }

    @Test
    @DisplayName("D2: filesystem:, unprefixed and comma-separated locations are all supported")
    void supportedLocations(@TempDir Path dir) throws Exception {
        for (String f : SuperUserDataInitializer.SEED_MIGRATION_FILES) {
            Files.writeString(dir.resolve(f), new ClassPathResource("db/migration/master/" + f)
                    .getContentAsString(StandardCharsets.UTF_8));
        }
        for (String locations : List.of("filesystem:" + dir, "db/migration/master",
                "classpath:nothing/here, classpath:db/migration/master/")) {
            DetectionReport report = initializer(locations, false, "", "").warnAboutKnownDefaultCredentials();
            assertThat(report.complete()).as(locations).isTrue();
            assertThat(report.vulnerable()).as(locations).hasSize(4);
        }
    }

    @Test
    @DisplayName("D2: unsupported location types (cloud storage, wildcards) are reported as incomplete")
    void unsupportedLocationsAreIncomplete() {
        assertThat(SuperUserDataInitializer.toSpringLocation("s3:bucket/migrations")).isNull();
        assertThat(SuperUserDataInitializer.toSpringLocation("classpath:db/**/master")).isNull();
        assertThat(initializer("s3:bucket/migrations", false, "", "").loadPublishedHashes().complete()).isFalse();
    }

    // =====================================================================================
    // One-time bootstrap
    // =====================================================================================

    @Test
    @DisplayName("Authorized bootstrap creates one ACTIVE Super Admin with a BCrypt-hashed password and a marker")
    void bootstrapCreatesHashedSuperAdmin(CapturedOutput output) {
        String email = "first.admin" + TEST_DOMAIN;
        Map<String, Snapshot> seedsBefore = snapshotSeeds();

        assertThat(bootstrap(email, STRONG_PASSWORD).bootstrapSuperAdmin()).isEqualTo(BootstrapResult.CREATED);

        PlatformUser created = user(email);
        assertThat(created.getPlatformRole()).isEqualTo(PlatformRole.PLATFORM_SUPER_ADMIN);
        assertThat(created.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(created.getSchoolId()).isNull();
        assertThat(created.getPasswordHash()).startsWith("$2").doesNotContain(STRONG_PASSWORD);
        assertThat(passwordEncoder.matches(STRONG_PASSWORD, created.getPasswordHash())).isTrue();
        assertThat(markerCount()).isEqualTo(1);
        assertThat(snapshotSeeds()).isEqualTo(seedsBefore);

        assertThat(authService.login(new LoginRequest(email, STRONG_PASSWORD), ClientInfo.UNKNOWN, "task-2-1")
                .getAccessToken()).isNotBlank();
        assertNoSecretsIn(output);
    }

    @Test
    @DisplayName("Flag left ON: a second start with a DIFFERENT email creates nothing")
    void flagLeftOnIsStillOneTime() {
        assertThat(bootstrap("first.admin" + TEST_DOMAIN, STRONG_PASSWORD).bootstrapSuperAdmin())
                .isEqualTo(BootstrapResult.CREATED);

        assertThat(bootstrap("second.admin" + TEST_DOMAIN, STRONG_PASSWORD).bootstrapSuperAdmin())
                .isEqualTo(BootstrapResult.REFUSED_ALREADY_COMPLETED);
        assertThat(userRepository.existsByEmailIgnoreCase("second.admin" + TEST_DOMAIN)).isFalse();
        assertThat(markerCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("Still one-time even after the bootstrapped admin was demoted (marker is permanent)")
    void oneTimeEvenAfterAdminRemoved() {
        assertThat(bootstrap("first.admin" + TEST_DOMAIN, STRONG_PASSWORD).bootstrapSuperAdmin())
                .isEqualTo(BootstrapResult.CREATED);
        tx.executeWithoutResult(s -> jdbc.update(
                "UPDATE platform_user SET platform_role = 'PLATFORM_STAFF' WHERE email = ?", "first.admin" + TEST_DOMAIN));

        assertThat(bootstrap("third.admin" + TEST_DOMAIN, STRONG_PASSWORD).bootstrapSuperAdmin())
                .isEqualTo(BootstrapResult.REFUSED_ALREADY_COMPLETED);
        assertThat(superAdminEmails()).containsExactlyInAnyOrder("superuser@vidya.io", "admin@vidya.io");
    }

    @Test
    @DisplayName("Refused when a non-seeded Super Admin already exists (even a suspended one, without a marker)")
    void refusedWhenRealSuperAdminExists() {
        PlatformUser existing = newUser("existing.admin" + TEST_DOMAIN, PlatformRole.PLATFORM_SUPER_ADMIN);
        existing.setStatus(UserStatus.SUSPENDED);
        tx.executeWithoutResult(s -> userRepository.save(existing));

        assertRefusedBecauseSuperUserExists();
    }

    @Test
    @DisplayName("D1: an account with an effective grant-all role ASSIGNMENT blocks the bootstrap")
    void refusedWhenGrantAllAssignmentExists() {
        UUID staff = saveUser("platform.staff" + TEST_DOMAIN, PlatformRole.PLATFORM_STAFF, UserStatus.ACTIVE);
        assign(staff, superAdminRoleId(), null, null, true);

        assertRefusedBecauseSuperUserExists();
    }

    @Test
    @DisplayName("D1: a SUSPENDED account with a grant-all assignment still blocks (fail closed)")
    void refusedWhenSuspendedGrantAllAssignmentExists() {
        UUID staff = saveUser("suspended.staff" + TEST_DOMAIN, PlatformRole.PLATFORM_ADMIN, UserStatus.SUSPENDED);
        assign(staff, superAdminRoleId(), null, Instant.now().plusSeconds(86400), true);

        assertRefusedBecauseSuperUserExists();
    }

    @Test
    @DisplayName("D1: an account type whose own global role was made grant-all blocks the bootstrap")
    void refusedWhenAccountTypeRoleGrantsAll() {
        saveUser("platform.admin" + TEST_DOMAIN, PlatformRole.PLATFORM_ADMIN, UserStatus.ACTIVE);
        tx.executeWithoutResult(s -> jdbc.update("UPDATE access_role SET grants_all_permissions = TRUE "
                + "WHERE role_code = 'PLATFORM_ADMIN' AND school_id IS NULL"));

        assertRefusedBecauseSuperUserExists();
    }

    @Test
    @DisplayName("D1: a renamed seeded Super Admin counts as a real administrator and blocks the bootstrap")
    void refusedWhenSeedSuperAdminWasRenamed() {
        UUID adminId = SuperUserDataInitializer.SEEDED_ACCOUNTS.get("admin@vidya.io");
        tx.executeWithoutResult(s -> jdbc.update(
                "UPDATE platform_user SET email = 'real.owner@example.invalid' WHERE id = ?", adminId));

        assertRefusedBecauseSuperUserExists();
    }

    @Test
    @DisplayName("D1: assignments that confer NO effective access do not block (expired, inactive, other school, school account)")
    void nonEffectiveAssignmentsDoNotBlock() {
        UUID role = superAdminRoleId();
        UUID schoolId = jdbc.queryForObject("SELECT id FROM school ORDER BY id LIMIT 1", UUID.class); // seeded by V18
        assign(saveUser("expired" + TEST_DOMAIN, PlatformRole.PLATFORM_STAFF, UserStatus.ACTIVE),
                role, null, Instant.now().minusSeconds(60), true);
        assign(saveUser("inactive" + TEST_DOMAIN, PlatformRole.PLATFORM_STAFF, UserStatus.ACTIVE),
                role, null, null, false);
        assign(saveUser("future" + TEST_DOMAIN, PlatformRole.PLATFORM_STAFF, UserStatus.ACTIVE),
                role, Instant.now().plusSeconds(86400), null, true);
        assign(saveUser("other.school" + TEST_DOMAIN, PlatformRole.PLATFORM_STAFF, UserStatus.ACTIVE),
                role, null, null, true, schoolId);
        assign(saveUser("school.admin" + TEST_DOMAIN, PlatformRole.SCHOOL_ADMIN, UserStatus.ACTIVE),
                role, null, null, true);

        assertThat(bootstrapQueries.countEffectiveSuperUsersExcluding(
                SuperUserDataInitializer.SEEDED_SUPER_ADMINS, SuperUserDataInitializer.PLATFORM_SCOPE_ROLES)).isZero();
        assertThat(bootstrap("first.admin" + TEST_DOMAIN, STRONG_PASSWORD).bootstrapSuperAdmin())
                .isEqualTo(BootstrapResult.CREATED);
    }

    @Test
    @DisplayName("Refused for an email that already exists; that account is not modified")
    void refusedForExistingEmail() {
        String email = "staff.member" + TEST_DOMAIN;
        saveUser(email, PlatformRole.PLATFORM_STAFF, UserStatus.ACTIVE);
        Snapshot before = Snapshot.of(user(email));

        assertThat(bootstrap(email, STRONG_PASSWORD).bootstrapSuperAdmin())
                .isEqualTo(BootstrapResult.REFUSED_EMAIL_EXISTS);
        assertThat(Snapshot.of(user(email))).isEqualTo(before);
        assertThat(markerCount()).isZero();
    }

    @Test
    @DisplayName("Cannot provision the published default password or take over a seeded email")
    void cannotProvisionDefaultCredentials() {
        Map<String, Snapshot> before = snapshotSeeds();

        assertThat(bootstrap("new.admin" + TEST_DOMAIN, KNOWN).bootstrapSuperAdmin())
                .isEqualTo(BootstrapResult.REFUSED_INVALID_CONFIGURATION);
        assertThat(bootstrap("admin@vidya.io", STRONG_PASSWORD).bootstrapSuperAdmin())
                .isEqualTo(BootstrapResult.REFUSED_INVALID_CONFIGURATION);
        assertThat(bootstrap("superuser@vidya.io", STRONG_PASSWORD).bootstrapSuperAdmin())
                .isEqualTo(BootstrapResult.REFUSED_INVALID_CONFIGURATION);

        assertThat(snapshotSeeds()).isEqualTo(before);
        assertThat(userRepository.existsByEmailIgnoreCase("new.admin" + TEST_DOMAIN)).isFalse();
        assertThat(markerCount()).isZero();
    }

    @Test
    @DisplayName("Missing or weak credentials are refused, and the password never appears in logs")
    void missingOrWeakCredentialsRefused(CapturedOutput output) {
        for (String[] c : new String[][]{
                {"", STRONG_PASSWORD}, {"not-an-email", STRONG_PASSWORD}, {"new.admin" + TEST_DOMAIN, ""},
                {"new.admin" + TEST_DOMAIN, "Short#1a"}, {"new.admin" + TEST_DOMAIN, "alllowercase#2026x"},
                {"new.admin" + TEST_DOMAIN, "NoDigitsHere#Abcd"}, {"new.admin" + TEST_DOMAIN, "NoSymbols2026Abcd"}}) {
            assertThat(bootstrap(c[0], c[1]).bootstrapSuperAdmin())
                    .as("email=%s", c[0]).isEqualTo(BootstrapResult.REFUSED_INVALID_CONFIGURATION);
        }
        assertThat(userRepository.existsByEmailIgnoreCase("new.admin" + TEST_DOMAIN)).isFalse();
        assertThat(output.getAll()).doesNotContain("Short#1a", "alllowercase#2026x", "NoDigitsHere#Abcd",
                "NoSymbols2026Abcd", STRONG_PASSWORD);
    }

    // =====================================================================================
    // D4: atomic, D5: locking, D6: no leakage
    // =====================================================================================

    @Test
    @DisplayName("D4: a failing marker insert rolls back the administrator insert; no partial state remains")
    void markerFailureRollsBackEverything(CapturedOutput output) {
        String email = "rollback.admin" + TEST_DOMAIN;
        tx.executeWithoutResult(s -> {
            jdbc.execute("""
                    CREATE OR REPLACE FUNCTION t211_fail_bootstrap_marker() RETURNS trigger AS $$
                    BEGIN
                      IF NEW.entity_type = 'PLATFORM_SUPER_ADMIN_BOOTSTRAP' THEN
                        RAISE EXCEPTION 'simulated marker failure';
                      END IF;
                      RETURN NEW;
                    END $$ LANGUAGE plpgsql""");
            jdbc.execute("CREATE TRIGGER t211_fail_bootstrap_marker BEFORE INSERT ON audit_log "
                    + "FOR EACH ROW EXECUTE FUNCTION t211_fail_bootstrap_marker()");
        });
        try {
            assertThat(bootstrap(email, STRONG_PASSWORD).bootstrapSuperAdmin()).isEqualTo(BootstrapResult.FAILED);

            assertThat(userRepository.existsByEmailIgnoreCase(email)).as("administrator rolled back").isFalse();
            assertThat(markerCount()).as("no marker").isZero();
            assertThat(superAdminEmails()).containsExactlyInAnyOrder("superuser@vidya.io", "admin@vidya.io");
            assertThat(advisoryLocksHeld()).as("lock released").isZero();
            assertThat(output.getAll()).contains("Super Admin bootstrap FAILED and was rolled back")
                    .contains("SQLState P0001");
        } finally {
            tx.executeWithoutResult(s -> {
                jdbc.execute("DROP TRIGGER IF EXISTS t211_fail_bootstrap_marker ON audit_log");
                jdbc.execute("DROP FUNCTION IF EXISTS t211_fail_bootstrap_marker()");
            });
        }
        // Once the cause is gone, a retry works (nothing half-done blocks it)
        assertThat(bootstrap(email, STRONG_PASSWORD).bootstrapSuperAdmin()).isEqualTo(BootstrapResult.CREATED);
    }

    @Test
    @DisplayName("D5: bootstraps block on a lock held by another connection; after release exactly one admin and one marker")
    void advisoryLockSerialisesBootstraps() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try (Connection holder = DriverManager.getConnection(POSTGRES.getJdbcUrl(), "postgres", "postgres")) {
            holder.setAutoCommit(false);
            try (Statement st = holder.createStatement()) {
                st.execute("SELECT pg_advisory_xact_lock(" + SuperAdminBootstrapQueries.BOOTSTRAP_LOCK_KEY + ")");
            }

            Future<BootstrapResult> a = pool.submit(() -> bootstrap("node.a" + TEST_DOMAIN, STRONG_PASSWORD).bootstrapSuperAdmin());
            Future<BootstrapResult> b = pool.submit(() -> bootstrap("node.b" + TEST_DOMAIN, STRONG_PASSWORD).bootstrapSuperAdmin());

            // Deterministic: wait until PostgreSQL reports both sessions waiting for this advisory lock
            awaitAdvisoryLockWaiters(2, Duration.ofSeconds(30));
            assertThat(a.isDone()).isFalse();
            assertThat(b.isDone()).isFalse();
            assertThat(markerCount()).isZero();
            assertThat(superAdminEmails()).hasSize(2);

            holder.commit(); // releases the lock

            List<BootstrapResult> results = List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS));
            assertThat(results).containsExactlyInAnyOrder(BootstrapResult.CREATED, BootstrapResult.REFUSED_ALREADY_COMPLETED);
            assertThat(superAdminEmails()).hasSize(3);
            assertThat(markerCount()).isEqualTo(1);
            assertThat(advisoryLocksHeld()).isZero();
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    @DisplayName("D6: a database error with the failing row (incl. hash) is never logged")
    void databaseErrorDetailsAreNotLogged(CapturedOutput output) {
        String email = "leak.probe" + TEST_DOMAIN;
        // A CHECK violation makes PostgreSQL report "Failing row contains (...)" with every column
        tx.executeWithoutResult(s -> jdbc.execute(
                "ALTER TABLE platform_user ADD CONSTRAINT t211_leak_probe CHECK (email NOT LIKE 'leak.probe%') NOT VALID"));
        try {
            assertThat(bootstrap(email, STRONG_PASSWORD).bootstrapSuperAdmin()).isEqualTo(BootstrapResult.FAILED);

            assertThat(output.getAll())
                    .contains("Super Admin bootstrap FAILED and was rolled back")
                    .contains("SQLState 23514")
                    .containsPattern("bootstrapAttempt=[0-9a-f-]{36}")
                    .doesNotContain("Failing row")
                    .doesNotContain(email); // no row values (the batch entry used to inline them all)
            assertNoSecretsIn(output);
            assertThat(userRepository.existsByEmailIgnoreCase(email)).isFalse();
            assertThat(markerCount()).isZero();
        } finally {
            tx.executeWithoutResult(s -> jdbc.execute("ALTER TABLE platform_user DROP CONSTRAINT IF EXISTS t211_leak_probe"));
        }
    }

    @Test
    @DisplayName("D6: safeCause lists class names and SQLState only, never messages")
    void safeCauseHasNoMessages() {
        var sql = new java.sql.SQLException("Failing row contains (secret-hash)", "23514");
        var wrapped = new RuntimeException("outer message with secret-hash", sql);

        assertThat(SuperUserDataInitializer.safeCause(wrapped))
                .isEqualTo("RuntimeException <- SQLException (SQLState 23514)")
                .doesNotContain("secret-hash");
    }

    @Nested
    @DisplayName("Password policy")
    class PasswordPolicy {
        @Test
        void acceptsStrongPassword() {
            assertThat(SuperUserDataInitializer.passwordProblem(STRONG_PASSWORD)).isNull();
        }

        @Test
        void rejectsKnownDefaultInAnyCase() {
            assertThat(SuperUserDataInitializer.passwordProblem(KNOWN)).contains("publicly known");
            assertThat(SuperUserDataInitializer.passwordProblem(KNOWN.toUpperCase())).contains("publicly known");
        }

        @Test
        void rejectsOverBcryptLimit() {
            assertThat(SuperUserDataInitializer.passwordProblem("Aa1!" + "x".repeat(70))).contains("72 bytes");
        }

        @Test
        void problemMessagesNeverContainThePassword() {
            for (String p : List.of("Short#1a", "alllowercase#2026x", "NoSymbols2026Abcd")) {
                assertThat(SuperUserDataInitializer.passwordProblem(p)).doesNotContain(p);
            }
        }

        @Test
        void settingsToStringRedactsPassword() {
            var s = new SuperUserDataInitializer.BootstrapSettings(true, "a@b.co", STRONG_PASSWORD, "A", "B");
            assertThat(s.toString()).doesNotContain(STRONG_PASSWORD).contains("<redacted>");
        }
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private SuperUserDataInitializer bootstrap(String email, String password) {
        return initializer(DEFAULT_LOCATIONS, true, email, password);
    }

    private SuperUserDataInitializer initializer(String locations, boolean enabled, String email, String password) {
        return new SuperUserDataInitializer(userRepository, auditLogRepository, passwordEncoder, bootstrapQueries,
                masterTx, locations, enabled, email, password, "Test", "Admin");
    }

    private void assertRefusedBecauseSuperUserExists() {
        assertThat(bootstrap("new.admin" + TEST_DOMAIN, STRONG_PASSWORD).bootstrapSuperAdmin())
                .isEqualTo(BootstrapResult.REFUSED_SUPER_ADMIN_EXISTS);
        assertThat(userRepository.existsByEmailIgnoreCase("new.admin" + TEST_DOMAIN)).isFalse();
        assertThat(markerCount()).isZero();
    }

    private PlatformUser newUser(String email, PlatformRole role) {
        return new PlatformUser("USR-T211-" + Math.abs(email.hashCode()), email,
                passwordEncoder.encode("Some#Test-Pass2026"), "Test", "User", null, role);
    }

    private UUID saveUser(String email, PlatformRole role, UserStatus status) {
        PlatformUser u = newUser(email, role);
        u.setStatus(status);
        return tx.execute(s -> userRepository.save(u).getId());
    }

    private UUID superAdminRoleId() {
        return jdbc.queryForObject(
                "SELECT id FROM access_role WHERE role_code = 'PLATFORM_SUPER_ADMIN' AND school_id IS NULL", UUID.class);
    }

    private void assign(UUID userId, UUID roleId, Instant validFrom, Instant validUntil, boolean active) {
        assign(userId, roleId, validFrom, validUntil, active, null);
    }

    private void assign(UUID userId, UUID roleId, Instant validFrom, Instant validUntil, boolean active, UUID schoolId) {
        tx.executeWithoutResult(s -> jdbc.update(
                "INSERT INTO user_role_assignment (id, user_id, role_id, school_id, is_active, valid_from, valid_until, "
                        + "created_at, updated_at, version) VALUES (?, ?, ?, ?, ?, ?, ?, NOW(), NOW(), 0)",
                UUID.randomUUID(), userId, roleId, schoolId, active,
                validFrom == null ? null : Timestamp.from(validFrom),
                validUntil == null ? null : Timestamp.from(validUntil)));
    }

    private void awaitAdvisoryLockWaiters(int expected, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted", Integer.class);
            if (waiting != null && waiting >= expected) {
                return;
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("Bootstraps did not block on the advisory lock within " + timeout);
    }

    private int advisoryLocksHeld() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pg_locks WHERE locktype = 'advisory'", Integer.class);
        return n == null ? 0 : n;
    }

    private int markerCount() {
        return tx.execute(s -> auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(
                SuperUserDataInitializer.BOOTSTRAP_MARKER_TYPE, SuperUserDataInitializer.BOOTSTRAP_MARKER_ID,
                PageRequest.of(0, 10)).getNumberOfElements());
    }

    private List<String> superAdminEmails() {
        return jdbc.queryForList("SELECT email FROM platform_user WHERE platform_role = 'PLATFORM_SUPER_ADMIN'", String.class);
    }

    private PlatformUser user(String email) {
        return tx.execute(s -> userRepository.findByEmailIgnoreCase(email).orElseThrow());
    }

    private Snapshot snapshotById(UUID id) {
        return tx.execute(s -> Snapshot.of(userRepository.findById(id).orElseThrow()));
    }

    private void setPassword(String email, String password) {
        String hash = passwordEncoder.encode(password);
        tx.executeWithoutResult(s -> jdbc.update("UPDATE platform_user SET password_hash = ? WHERE email = ?", hash, email));
    }

    private Map<String, Snapshot> snapshotSeeds() {
        Map<String, Snapshot> map = new TreeMap<>();
        SEED_ROLES.keySet().forEach(email -> map.put(email, Snapshot.of(user(email))));
        return map;
    }

    private static void assertNoSecretsIn(CapturedOutput output) {
        assertThat(output.getAll())
                .doesNotContain(STRONG_PASSWORD)
                .doesNotContain(KNOWN)
                .doesNotContainPattern(BCRYPT.pattern());
    }

    /** The BCrypt hash that V22 (and V18) wrote for the seeded accounts. Never printed. */
    private static String seedHashFromMigration() throws Exception {
        String sql = new ClassPathResource("db/migration/master/V22__seed_superuser_and_auto_role_support.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        Matcher m = BCRYPT.matcher(sql);
        assertThat(m.find()).as("seed hash present in V22").isTrue();
        return m.group();
    }

    /** Every field the old initializer used to overwrite, plus identity and audit columns. */
    private record Snapshot(Object id, String email, String passwordHash, PlatformRole role, UserStatus status,
                            int failedAttempts, Instant lockedUntil, Instant updatedAt, Long version) {
        static Snapshot of(PlatformUser u) {
            return new Snapshot(u.getId(), u.getEmail(), u.getPasswordHash(), u.getPlatformRole(), u.getStatus(),
                    u.getFailedLoginAttempts(), u.getLockedUntil(), u.getUpdatedAt(), u.getVersion());
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Snapshot s && Objects.equals(id, s.id) && Objects.equals(email, s.email)
                    && Objects.equals(passwordHash, s.passwordHash) && role == s.role && status == s.status
                    && failedAttempts == s.failedAttempts && Objects.equals(lockedUntil, s.lockedUntil)
                    && Objects.equals(updatedAt, s.updatedAt) && Objects.equals(version, s.version);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, role, status);
        }

        @Override
        public String toString() {
            // Keep hashes out of assertion messages and test reports.
            return "Snapshot[id=" + id + ", email=" + email + ", role=" + role + ", status=" + status
                    + ", failed=" + failedAttempts + ", lockedUntil=" + lockedUntil + ", updatedAt=" + updatedAt
                    + ", version=" + version + ", passwordHash=<redacted>]";
        }
    }
}
