package com.vidya.security.init;

import com.vidya.common.correlation.MdcKeys;
import com.vidya.common.util.CodeGenerator;
import com.vidya.master.audit.entity.AuditLog;
import com.vidya.master.audit.repository.AuditLogRepository;
import com.vidya.security.access.AccessScope;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.repository.PlatformUserRepository;
import com.vidya.security.repository.SuperAdminBootstrapQueries;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Startup security checks for platform administrator accounts, plus an opt-in, one-time bootstrap
 * of the first Super Admin.
 *
 * <h2>What it never does</h2>
 * It <strong>never modifies an existing account</strong>: no password reset, no role change, no
 * reactivation, no unlocking, no deletion. (An earlier version reset two accounts to a hardcoded
 * password, reactivated and unlocked them, and forced their role on every startup.)
 *
 * <h2>1. Published-credential detection (every startup, read-only)</h2>
 * Migrations V18 and V22 seeded four accounts with a password hash committed to source control, and
 * the earlier version of this class forced a hardcoded password onto two of them. On every startup
 * this class checks, without changing anything:
 * <ul>
 *   <li>the four seeded rows, found by their fixed ids AND their emails (renaming does not hide them);</li>
 *   <li>every account whose hash equals a hash published in V18/V22 (copied hashes).</li>
 * </ul>
 * The published hashes are read from the configured master Flyway location(s)
 * ({@code vidya.flyway.master.locations}). If they cannot all be read, the check is reported as
 * INCOMPLETE (never as passed) and the bootstrap below refuses to run.
 * Rotation is manual: {@code docs/security/DEFAULT_CREDENTIALS_RUNBOOK.md}.
 *
 * <h2>2. One-time Super Admin bootstrap (off by default, every profile)</h2>
 * Creates one {@code PLATFORM_SUPER_ADMIN} only when ALL of these hold:
 * <ol>
 *   <li>{@code vidya.bootstrap.super-admin.enabled=true} is set explicitly;</li>
 *   <li>email and password come from configuration (environment), with no defaults;</li>
 *   <li>the password passes {@link #passwordProblem(String)} (strong, not the known default);</li>
 *   <li>the published-credential check can be completed;</li>
 *   <li>the bootstrap has never completed on this database (permanent marker row in
 *       {@code audit_log}): so a flag left on can never create a second account, even with a
 *       different email or after the first one is removed;</li>
 *   <li>no account other than the two unmodified seeded Super Admins is, or can become, a full super
 *       user (see {@link SuperAdminBootstrapQueries#countEffectiveSuperUsersExcluding});</li>
 *   <li>no account with that email exists.</li>
 * </ol>
 * The account and the marker are written in one master transaction, under a PostgreSQL advisory
 * lock so that two servers starting at once behave as one. Passwords, hashes and database error
 * details are never logged.
 */
@Slf4j
@Component
public class SuperUserDataInitializer implements ApplicationRunner {

    /** Accounts seeded by master migrations V18/V22: email → fixed id from the migration. */
    public static final Map<String, UUID> SEEDED_ACCOUNTS = orderedMap(
            "superuser@vidya.io", UUID.fromString("a0000000-0000-0000-0000-000000000000"),
            "admin@vidya.io", UUID.fromString("a0000000-0000-0000-0000-000000000001"),
            "agency.lead@edupartners.org", UUID.fromString("a0000000-0000-0000-0000-000000000002"),
            "agent.rahul@edupartners.org", UUID.fromString("a0000000-0000-0000-0000-000000000003"));

    /** The two seeded Super Admins: id → email. Excluded from the bootstrap check only while BOTH match. */
    static final Map<UUID, String> SEEDED_SUPER_ADMINS = Map.of(
            SEEDED_ACCOUNTS.get("superuser@vidya.io"), "superuser@vidya.io",
            SEEDED_ACCOUNTS.get("admin@vidya.io"), "admin@vidya.io");

    /**
     * The password named in a comment in migration V18, and forced onto superuser@ and admin@ by the
     * earlier version of this class on every startup. Used ONLY to detect accounts that still accept
     * it and to refuse it for the bootstrap. It is never written to any account.
     */
    static final String KNOWN_SEED_PASSWORD = "Password@123";

    /** Seed migrations that contain password hashes. Each must be found and yield at least one hash. */
    static final List<String> SEED_MIGRATION_FILES = List.of(
            "V18__seed_initial_master_data.sql",
            "V22__seed_superuser_and_auto_role_support.sql");
    private static final Pattern BCRYPT_HASH = Pattern.compile("\\$2[aby]\\$\\d{2}\\$[A-Za-z0-9./]{53}");

    /** {@code audit_log.entity_type} / {@code entity_id} of the permanent "bootstrap done" marker. */
    static final String BOOTSTRAP_MARKER_TYPE = "PLATFORM_SUPER_ADMIN_BOOTSTRAP";
    static final UUID BOOTSTRAP_MARKER_ID =
            UUID.nameUUIDFromBytes("vidya:platform-super-admin-bootstrap".getBytes(StandardCharsets.UTF_8));

    static final int MIN_PASSWORD_LENGTH = 12;
    /** BCrypt only uses the first 72 bytes; longer passwords are rejected by the encoder. */
    static final int MAX_PASSWORD_BYTES = 72;
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    /** Account types with PLATFORM scope: the only ones that may hold a grant-all role. */
    static final List<String> PLATFORM_SCOPE_ROLES = Arrays.stream(PlatformRole.values())
            .filter(r -> r.getScope() == AccessScope.PLATFORM).map(Enum::name).toList();

    private final PlatformUserRepository userRepository;
    private final AuditLogRepository auditLogRepository;
    private final PasswordEncoder passwordEncoder;
    private final SuperAdminBootstrapQueries bootstrapQueries;
    private final TransactionTemplate writeTx;
    private final TransactionTemplate readTx;
    private final String masterMigrationLocations;
    private final BootstrapSettings settings;
    private final ResourceLoader resourceLoader = new DefaultResourceLoader();

    public SuperUserDataInitializer(
            PlatformUserRepository userRepository,
            AuditLogRepository auditLogRepository,
            PasswordEncoder passwordEncoder,
            SuperAdminBootstrapQueries bootstrapQueries,
            @Qualifier("masterTransactionManager") PlatformTransactionManager masterTransactionManager,
            @Value("${vidya.flyway.master.locations:classpath:db/migration/master}") String masterMigrationLocations,
            @Value("${vidya.bootstrap.super-admin.enabled:false}") boolean enabled,
            @Value("${vidya.bootstrap.super-admin.email:}") String email,
            @Value("${vidya.bootstrap.super-admin.password:}") String password,
            @Value("${vidya.bootstrap.super-admin.first-name:Platform}") String firstName,
            @Value("${vidya.bootstrap.super-admin.last-name:Administrator}") String lastName) {
        this.userRepository = userRepository;
        this.auditLogRepository = auditLogRepository;
        this.passwordEncoder = passwordEncoder;
        this.bootstrapQueries = bootstrapQueries;
        this.writeTx = new TransactionTemplate(masterTransactionManager);
        this.readTx = new TransactionTemplate(masterTransactionManager);
        this.readTx.setReadOnly(true);
        this.masterMigrationLocations = masterMigrationLocations;
        this.settings = new BootstrapSettings(enabled, email, password, firstName, lastName);
    }

    @Override
    public void run(ApplicationArguments args) {
        warnAboutKnownDefaultCredentials();
        if (settings.enabled()) {
            bootstrapSuperAdmin();
        }
    }

    // ============================== 1. detection (read-only) ==============================

    /** Result of the published-credential check. */
    record DetectionReport(List<String> vulnerable, boolean complete, List<String> unreadable) {
    }

    /** Published hashes, and the seed migrations that could not be read. */
    record PublishedHashes(Set<String> hashes, List<String> unreadable) {
        boolean complete() {
            return unreadable.isEmpty();
        }
    }

    /**
     * Checks the seeded rows (by id and by email) and every account carrying a published hash, and
     * logs the result. Never modifies anything and never claims success if the check was incomplete.
     */
    DetectionReport warnAboutKnownDefaultCredentials() {
        PublishedHashes published = loadPublishedHashes();
        Set<UUID> seedIds = new HashSet<>(SEEDED_ACCOUNTS.values());

        List<String> found = readTx.execute(status -> {
            List<String> lines = new ArrayList<>();
            for (PlatformUser user : bootstrapQueries.findCredentialCheckCandidates(
                    seedIds, SEEDED_ACCOUNTS.keySet(), published.hashes())) {
                String reason = null;
                if (user.getPasswordHash() != null && published.hashes().contains(user.getPasswordHash())) {
                    reason = "still has the password hash published in migrations V18/V22";
                } else if (acceptsKnownSeedPassword(user)) {
                    reason = "accepts the published default password";
                }
                if (reason != null) {
                    String origin = seedIds.contains(user.getId()) ? "seeded account" : "account " + user.getUserCode();
                    lines.add(user.getEmail() + " (" + user.getPlatformRole() + ", " + user.getStatus()
                            + ", " + origin + "): " + reason);
                }
            }
            return lines;
        });
        List<String> vulnerable = found == null ? List.of() : List.copyOf(found);

        if (!vulnerable.isEmpty()) {
            log.error("""

                    ********************************************************************************
                    [SECURITY] {} account(s) still use PUBLICLY KNOWN credentials
                    (migrations V18/V22 or the old startup initializer). Treat them as compromised:
                      {}
                    Nothing was changed automatically. Rotate or suspend these accounts now:
                      docs/security/DEFAULT_CREDENTIALS_RUNBOOK.md
                    ********************************************************************************""",
                    vulnerable.size(), String.join("\n  ", vulnerable));
        }
        if (!published.complete()) {
            log.error("""

                    ********************************************************************************
                    [SECURITY CHECK INCOMPLETE] Could not read the published password hashes from
                    {} in vidya.flyway.master.locations [{}].
                    Accounts carrying those hashes may NOT have been detected. The Super Admin
                    bootstrap is disabled until this check can be completed.
                    ********************************************************************************""",
                    published.unreadable(), masterMigrationLocations);
        } else if (vulnerable.isEmpty()) {
            log.info("[Security] Default-credential check passed: no account uses a published credential");
        }
        return new DetectionReport(vulnerable, published.complete(), published.unreadable());
    }

    /**
     * Reads every BCrypt hash from the seed migrations in the configured master Flyway location(s):
     * {@code classpath:…}, {@code filesystem:…} or no prefix (classpath), comma-separated.
     * A seed file counts as read only if it is found and contains at least one hash.
     */
    PublishedHashes loadPublishedHashes() {
        Set<String> hashes = new HashSet<>();
        List<String> unreadable = new ArrayList<>();
        List<String> locations = Arrays.stream(masterMigrationLocations.split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).toList();
        for (String file : SEED_MIGRATION_FILES) {
            boolean found = false;
            for (String location : locations) {
                String base = toSpringLocation(location);
                if (base == null) {
                    continue; // unsupported location type: cannot be checked here
                }
                Resource resource = resourceLoader.getResource(base + "/" + file);
                if (!resource.exists()) {
                    continue;
                }
                try {
                    Matcher m = BCRYPT_HASH.matcher(resource.getContentAsString(StandardCharsets.UTF_8));
                    while (m.find()) {
                        hashes.add(m.group());
                        found = true;
                    }
                } catch (java.io.IOException | RuntimeException ex) {
                    log.warn("[Security] Could not read seed migration {} ({})", file, ex.getClass().getSimpleName());
                }
                if (found) {
                    break;
                }
            }
            if (!found) {
                unreadable.add(file);
            }
        }
        return new PublishedHashes(Set.copyOf(hashes), List.copyOf(unreadable));
    }

    /** Flyway location → Spring resource location, or {@code null} if it cannot be read here. */
    static String toSpringLocation(String flywayLocation) {
        String location = flywayLocation.endsWith("/")
                ? flywayLocation.substring(0, flywayLocation.length() - 1) : flywayLocation;
        if (location.contains("*") || location.contains("?")) {
            return null; // wildcards: cannot tell which file is the seed migration
        }
        if (location.startsWith("classpath:")) {
            return location;
        }
        if (location.startsWith("filesystem:")) {
            return "file:" + location.substring("filesystem:".length());
        }
        if (location.contains(":")) {
            return null; // s3:, gcs:, … are not supported by this check
        }
        return "classpath:" + location; // Flyway's default prefix
    }

    private boolean acceptsKnownSeedPassword(PlatformUser user) {
        String hash = user.getPasswordHash();
        if (hash == null || hash.isBlank()) {
            return false;
        }
        try {
            return passwordEncoder.matches(KNOWN_SEED_PASSWORD, hash);
        } catch (RuntimeException notAHash) {
            return false; // unusable/disabled hash: cannot be used to sign in
        }
    }

    // ============================== 2. one-time bootstrap ==============================

    /** Outcome of a bootstrap attempt (for logs and tests). */
    enum BootstrapResult {
        CREATED,
        REFUSED_INVALID_CONFIGURATION,
        REFUSED_SECURITY_CHECK_INCOMPLETE,
        REFUSED_ALREADY_COMPLETED,
        REFUSED_SUPER_ADMIN_EXISTS,
        REFUSED_EMAIL_EXISTS,
        /** A database error; everything was rolled back. */
        FAILED
    }

    BootstrapResult bootstrapSuperAdmin() {
        String email = settings.email() == null ? "" : settings.email().trim().toLowerCase(Locale.ROOT);
        String configProblem = configurationProblem(email, settings.password());
        if (configProblem != null) {
            log.error("[Security] Super Admin bootstrap is enabled but REFUSED: {}. No account was created.", configProblem);
            return BootstrapResult.REFUSED_INVALID_CONFIGURATION;
        }

        PublishedHashes published = loadPublishedHashes();
        if (!published.complete()) {
            log.error("[Security] Super Admin bootstrap is enabled but REFUSED: SECURITY CHECK INCOMPLETE "
                    + "(could not read {} from vidya.flyway.master.locations). No account was created.",
                    published.unreadable());
            return BootstrapResult.REFUSED_SECURITY_CHECK_INCOMPLETE;
        }

        String attemptId = Optional.ofNullable(MDC.get(MdcKeys.CORRELATION_ID)).orElse(UUID.randomUUID().toString());
        try {
            return writeTx.execute(status -> provision(email, attemptId));
        } catch (RuntimeException ex) {
            // The transaction is already rolled back. Never log the exception message or stack trace:
            // database errors can contain the failing row, including the password hash.
            log.error("[Security] Super Admin bootstrap FAILED and was rolled back: no account and no marker "
                    + "were saved. Cause: {} [bootstrapAttempt={}]. Database error details are suppressed "
                    + "on purpose; use this time and SQLState to find the error in the database server log.",
                    safeCause(ex), attemptId);
            return BootstrapResult.FAILED;
        }
    }

    /** Runs inside the master write transaction. */
    private BootstrapResult provision(String email, String attemptId) {
        // One server at a time; the lock is released when this transaction ends.
        bootstrapQueries.lockBootstrap();

        Optional<AuditLog> marker = auditLogRepository
                .findByEntityTypeAndEntityIdOrderByCreatedAtDesc(
                        BOOTSTRAP_MARKER_TYPE, BOOTSTRAP_MARKER_ID, PageRequest.of(0, 1))
                .stream().findFirst();
        if (marker.isPresent()) {
            log.warn("[Security] Super Admin bootstrap is enabled but was already completed on {}. "
                    + "It can run only once per database; nothing was created. Turn the flag off.",
                    marker.get().getCreatedAt());
            return BootstrapResult.REFUSED_ALREADY_COMPLETED;
        }

        long superUsers = bootstrapQueries.countEffectiveSuperUsersExcluding(SEEDED_SUPER_ADMINS, PLATFORM_SCOPE_ROLES);
        if (superUsers > 0) {
            log.warn("[Security] Super Admin bootstrap is enabled but REFUSED: {} account(s) other than the "
                    + "unmodified seeded Super Admins already are, or can become, full super users "
                    + "(Super Admin account type or a grant-all role assignment). Turn the flag off.", superUsers);
            return BootstrapResult.REFUSED_SUPER_ADMIN_EXISTS;
        }

        if (userRepository.existsByEmailIgnoreCase(email)) {
            log.warn("[Security] Super Admin bootstrap is enabled but REFUSED: an account with email [{}] "
                    + "already exists. Existing accounts are never modified.", email);
            return BootstrapResult.REFUSED_EMAIL_EXISTS;
        }

        PlatformUser admin = new PlatformUser(CodeGenerator.userCode(), email,
                passwordEncoder.encode(settings.password()),
                settings.firstName(), settings.lastName(), null, PlatformRole.PLATFORM_SUPER_ADMIN);
        admin = userRepository.save(admin);

        auditLogRepository.save(new AuditLog(BOOTSTRAP_MARKER_TYPE, BOOTSTRAP_MARKER_ID, "CREATE", null,
                "{\"userId\":\"" + admin.getId() + "\",\"userCode\":\"" + admin.getUserCode() + "\"}",
                null, "SYSTEM", attemptId, null));
        // Write both rows now, inside the try above, so any database error is handled there and
        // rolls back both rows.
        userRepository.flush();

        log.warn("[Security] Super Admin bootstrap CREATED account [{}] ({}) [bootstrapAttempt={}]. This was a "
                + "one-time action. Now remove VIDYA_BOOTSTRAP_SUPER_ADMIN_ENABLED and "
                + "VIDYA_BOOTSTRAP_SUPER_ADMIN_PASSWORD from the environment.",
                admin.getEmail(), admin.getUserCode(), attemptId);
        return BootstrapResult.CREATED;
    }

    /** Exception class names along the cause chain, plus the SQLState if any. Never messages. */
    static String safeCause(Throwable ex) {
        List<String> names = new ArrayList<>();
        String sqlState = null;
        Throwable t = ex;
        while (t != null && names.size() < 8) {
            names.add(t.getClass().getSimpleName());
            if (sqlState == null && t instanceof SQLException sql) {
                sqlState = sql.getSQLState();
            }
            t = t.getCause() == t ? null : t.getCause();
        }
        return String.join(" <- ", names) + (sqlState != null ? " (SQLState " + sqlState + ")" : "");
    }

    private static String configurationProblem(String email, String password) {
        if (email.isEmpty()) {
            return "vidya.bootstrap.super-admin.email (VIDYA_BOOTSTRAP_SUPER_ADMIN_EMAIL) is not set";
        }
        if (email.length() > 255 || !EMAIL.matcher(email).matches()) {
            return "vidya.bootstrap.super-admin.email is not a valid email address";
        }
        if (SEEDED_ACCOUNTS.containsKey(email)) {
            return "the email belongs to a publicly seeded account; choose a different one";
        }
        return passwordProblem(password);
    }

    /** Returns why the password is not acceptable, or {@code null}. Never includes the password. */
    static String passwordProblem(String password) {
        if (password == null || password.isEmpty()) {
            return "vidya.bootstrap.super-admin.password (VIDYA_BOOTSTRAP_SUPER_ADMIN_PASSWORD) is not set";
        }
        if (password.equalsIgnoreCase(KNOWN_SEED_PASSWORD)) {
            return "the password is the publicly known default password";
        }
        if (password.length() < MIN_PASSWORD_LENGTH) {
            return "the password must be at least " + MIN_PASSWORD_LENGTH + " characters";
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            return "the password must be at most " + MAX_PASSWORD_BYTES + " bytes";
        }
        boolean upper = password.chars().anyMatch(Character::isUpperCase);
        boolean lower = password.chars().anyMatch(Character::isLowerCase);
        boolean digit = password.chars().anyMatch(Character::isDigit);
        boolean symbol = password.chars().anyMatch(c -> !Character.isLetterOrDigit(c) && !Character.isWhitespace(c));
        if (!(upper && lower && digit && symbol)) {
            return "the password must contain an upper-case letter, a lower-case letter, a digit and a symbol";
        }
        return null;
    }

    record BootstrapSettings(boolean enabled, String email, String password, String firstName, String lastName) {
        @Override
        public String toString() {
            // Never let the password reach a log or an exception message.
            return "BootstrapSettings[enabled=" + enabled + ", email=" + email + ", password=<redacted>]";
        }
    }

    private static Map<String, UUID> orderedMap(Object... pairs) {
        Map<String, UUID> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], (UUID) pairs[i + 1]);
        }
        return Collections.unmodifiableMap(map);
    }
}
