package com.vidya.integration.payments;

import com.vidya.master.payment.management.PaymentManagementViews;
import com.vidya.master.payment.management.PlatformPaymentQueryService;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.PlanTier;
import com.vidya.master.subscription.management.PlanManagementViews.PlanTerms;
import com.vidya.master.subscription.management.PlatformPlanManagementService;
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
import org.springframework.data.domain.PageRequest;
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
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Step 3.9 Phase 1: the read-only platform payment pages ({@code /app/payments}) against PostgreSQL and Redis containers:
 * real sign-in, permissions resolved from the database (roles and overrides), method security on the web handlers and
 * the query service, the real query service and templates. Every school, plan, subscription, application, payment,
 * audit row and account is created by the test in throw-away containers.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@Testcontainers
class PaymentManagementPostgresIntegrationTest {

    private static final String PASSWORD = "Password@123";
    private static final Pattern ROW = Pattern.compile("data-payment=\"([^\"]+)\"");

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
        r.add("vidya.security.jwt.secret", () -> "step-3-9-payment-management-integration-secret-256-bits!!");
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
    @Autowired private PlatformPaymentQueryService payments;
    @Autowired @Qualifier("masterDataSource") private DataSource masterDataSource;
    @Autowired @Qualifier("masterEntityManagerFactory") private EntityManagerFactory masterEmf;
    @Autowired @Qualifier("masterTransactionManager") private PlatformTransactionManager masterTx;

    private MockMvc mvc;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private String passwordHash;
    private PlatformUser admin;
    private UUID planId;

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
        admin = user(PlatformRole.PLATFORM_ADMIN, null);
        if (planId == null) {
            planId = as(admin, () -> plans.createPlan("PM_" + shortId().toUpperCase(), new PlanTerms("Plan 1000", "Test plan",
                    BillingCycle.MONTHLY, new BigDecimal("1000.00"), "INR", 0, PlanTier.PRO, LocalDate.now(), List.of())));
            Long v = jdbc.queryForObject("SELECT version_lock FROM subscription_plan WHERE id = ?", Long.class, planId);
            as(admin, () -> plans.publish(planId, v == null ? 0 : v, false));
        }
    }

    // ================================================================== access

    @Test
    @DisplayName("Access: PAYMENT_READ on a platform account only; overrides cannot lift school or community accounts in; denials reveal nothing")
    void accessRules() throws Exception {
        School school = school("ACC");
        String code = payment(school.id(), null, null, "MANUAL", "SUCCESS", "777.00", Instant.now(), "UTR-ACC-" + shortId(), null, null);
        UUID id = paymentId(code);

        PlatformUser staffWith = user(PlatformRole.PLATFORM_STAFF, null);
        override(staffWith, "PAYMENT_READ", "GRANT");
        PlatformUser staffWithout = user(PlatformRole.PLATFORM_STAFF, null);
        PlatformUser owner = user(PlatformRole.SCHOOL_OWNER, school.id());
        PlatformUser community = user(PlatformRole.COMMUNITY_ADMIN, null);
        override(community, "PAYMENT_READ", "GRANT");
        assertThat(effectiveAccessService.resolveFresh(community).hasPermission("PAYMENT_READ"))
                .as("the community account really holds PAYMENT_READ").isTrue();
        assertThat(effectiveAccessService.resolveFresh(owner).hasPermission("PAYMENT_READ"))
                .as("the school owner holds PAYMENT_READ through its role").isTrue();
        assertThat(effectiveAccessService.resolveFresh(staffWithout).hasPermission("PAYMENT_READ")).isFalse();

        for (PlatformUser allowed : List.of(admin, staffWith)) {
            MockHttpSession web = webLogin(allowed);
            assertThat(page(web, "/app/payments?q=" + code)).contains(code).contains("href=\"/app/payments\"");
            assertThat(page(web, "/app/payments/" + id)).contains(code).contains("777.00");
        }
        for (PlatformUser denied : List.of(staffWithout, owner, community)) {
            MockHttpSession web = webLogin(denied);
            for (String path : List.of("/app/payments", "/app/payments?q=" + code, "/app/payments/" + id)) {
                MvcResult r = mvc.perform(get(path).session(web)).andReturn();
                assertThat(r.getResponse().getStatus()).as(denied.getPlatformRole() + " " + path).isEqualTo(403);
                String body = r.getResponse().getContentAsString();
                assertThat(body).doesNotContain(code).doesNotContain("777.00").doesNotContain(school.name());
            }
            // the menu entry is not offered either
            assertThat(page(web, "/app")).doesNotContain("href=\"/app/payments\"");
        }
        // signed out: sent to sign in
        assertThat(mvc.perform(get("/app/payments/" + id)).andReturn().getResponse().getRedirectedUrl()).endsWith("/login");
        assertThat(mvc.perform(get("/app/payments")).andReturn().getResponse().getRedirectedUrl()).endsWith("/login");

        // the query service refuses on its own too
        assertThatThrownBy(() -> as(community, () -> payments.payment(id))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> as(owner, () -> payments.payments(null, PageRequest.of(0, 10)))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> as(staffWithout, () -> payments.school(school.code()))).isInstanceOf(AccessDeniedException.class);

        // school-level REST reads are unchanged: the owner reads its own school's payments, not another school's
        School other = school("OTH");
        String ownerToken = token(owner);
        assertThat(rest("/api/v1/payments/school/" + school.id(), ownerToken)).isEqualTo(200);
        assertThat(rest("/api/v1/payments/" + code, ownerToken)).isEqualTo(200);
        assertThat(rest("/api/v1/payments/school/" + other.id(), ownerToken)).isEqualTo(403);
        assertThat(rest("/api/v1/payments/school/" + school.id(), token(admin))).isEqualTo(200);
    }

    // ================================================================== directory

    @Test
    @DisplayName("Directory: search modes, filters, IST day boundaries, sorting, paging, links, empty and invalid input")
    void directoryFiltersAndSearch() throws Exception {
        String tag = "pd" + shortId();
        School a = school(tag + " Alpha");
        School b = school(tag + " Beta");
        UUID subA = subscription(a.id());
        Onb onbA = onboarding(a.id());
        // 23:59:59 IST on 10 March, and 00:00:00 IST on 11 March
        String a1 = payment(a.id(), subA, onbA.id(), "MANUAL", "SUCCESS", "100.00", Instant.parse("2026-03-10T18:29:59Z"),
                "UTR-" + tag + "-1", null, null);
        String a2 = payment(a.id(), null, null, "RAZORPAY", "FAILED", "300.00", Instant.parse("2026-03-10T18:30:00Z"),
                null, "order_" + tag + "_2", null);
        String b1 = payment(b.id(), null, null, "CASHFREE", "PENDING", "200.00", Instant.parse("2026-03-11T10:00:00Z"),
                null, null, null);
        MockHttpSession web = webLogin(admin);

        // default sort: newest initiated first
        assertThat(rows(web, "/app/payments?q=" + tag)).containsExactly(b1, a2, a1);
        // partial, case-insensitive transaction code
        assertThat(rows(web, "/app/payments?q=" + a1.substring(4).toLowerCase())).containsExactly(a1);
        // school name and school code (partial, case-insensitive)
        assertThat(rows(web, "/app/payments?q=" + (tag + " beta").toUpperCase().replace(" ", "%20"))).containsExactly(b1);
        assertThat(rows(web, "/app/payments?q=" + a.code().substring(1).toLowerCase())).containsExactly(a2, a1);
        // provider ids: exact only
        assertThat(rows(web, "/app/payments?q=UTR-" + tag + "-1")).containsExactly(a1);
        assertThat(rows(web, "/app/payments?q=order_" + tag + "_2")).containsExactly(a2);
        assertThat(rows(web, "/app/payments?q=order_" + tag)).isEmpty();
        // a search for "%" or "_" is literal, not a wildcard
        assertThat(rows(web, "/app/payments?q=%25")).isEmpty();

        // filters
        assertThat(rows(web, "/app/payments?q=" + tag + "&status=FAILED")).containsExactly(a2);
        assertThat(rows(web, "/app/payments?q=" + tag + "&provider=cashfree")).containsExactly(b1);
        assertThat(rows(web, "/app/payments?school=" + b.code())).containsExactly(b1);
        assertThat(rows(web, "/app/payments?school=" + a.code().toLowerCase())).containsExactly(a2, a1);
        // initiated day in India time: 18:29:59Z is still 10 March, 18:30:00Z is already 11 March
        assertThat(rows(web, "/app/payments?q=" + tag + "&from=2026-03-10&to=2026-03-10")).containsExactly(a1);
        assertThat(rows(web, "/app/payments?q=" + tag + "&from=2026-03-11&to=2026-03-11")).containsExactly(b1, a2);
        assertThat(rows(web, "/app/payments?q=" + tag + "&from=2026-03-11")).containsExactly(b1, a2);
        assertThat(rows(web, "/app/payments?q=" + tag + "&to=2026-03-10")).containsExactly(a1);

        // sorting (whitelisted keys; unknown keys fall back to the default)
        assertThat(rows(web, "/app/payments?q=" + tag + "&sort=amount&dir=asc")).containsExactly(a1, b1, a2);
        assertThat(rows(web, "/app/payments?q=" + tag + "&sort=amount&dir=desc")).containsExactly(a2, b1, a1);
        assertThat(rows(web, "/app/payments?q=" + tag + "&sort=initiated&dir=asc")).containsExactly(a1, a2, b1);
        // an unknown sort key is ignored (initiated date is used; the requested direction is kept)
        assertThat(rows(web, "/app/payments?q=" + tag + "&sort=rawCallback&dir=asc")).containsExactly(a1, a2, b1);
        assertThat(rows(web, "/app/payments?q=" + tag + "&sort=rawCallback")).containsExactly(b1, a2, a1);

        // filter values round-trip into the form and the sort links
        String filtered = page(web, "/app/payments?q=" + tag + "&status=FAILED&provider=RAZORPAY&from=2026-03-01&to=2026-03-31&size=50");
        assertThat(filtered).contains("value=\"" + tag + "\"").contains("value=\"2026-03-01\"").contains("value=\"2026-03-31\"")
                .contains("<option value=\"FAILED\" selected=\"selected\">").contains("<option value=\"RAZORPAY\" selected=\"selected\">")
                .contains("<option value=\"50\" selected=\"selected\">");
        // the sort links keep every filter (parameter order is not significant)
        Matcher sortLink = Pattern.compile("href=\"(/app/payments\\?[^\"]*sort=amount[^\"]*)\"").matcher(filtered);
        assertThat(sortLink.find()).isTrue();
        assertThat(sortLink.group(1)).contains("q=" + tag).contains("status=FAILED").contains("provider=RAZORPAY")
                .contains("from=2026-03-01").contains("to=2026-03-31").contains("size=50");

        // empty results, unknown school, invalid dates
        assertThat(page(web, "/app/payments?q=" + tag + "&status=REFUNDED")).contains("No payments match these filters.");
        String unknown = page(web, "/app/payments?school=NO-SUCH-" + shortId());
        assertThat(unknown).contains("No school was found with that code");
        assertThat(ROW.matcher(unknown).find()).isFalse();
        String badDate = page(web, "/app/payments?q=" + tag + "&from=2026-02-30");
        assertThat(badDate).contains("Dates must be valid calendar dates");
        assertThat(rows(web, "/app/payments?q=" + tag + "&from=2026-02-30")).containsExactly(b1, a2, a1);
        assertThat(page(web, "/app/payments?q=" + tag + "&from=2026-03-12&to=2026-03-01")).contains("The start date was after the end date");

        // the link target used by the subscription and onboarding pages (/app/payments?q={code}) lists exactly that payment
        for (String c : List.of(a1, a2, b1)) {
            assertThat(rows(web, "/app/payments?q=" + c)).containsExactly(c);
        }
        // links from a row
        String list = page(web, "/app/payments?q=" + a1);
        assertThat(list).contains("href=\"/app/payments/" + paymentId(a1) + "\"").contains("href=\"/app/schools/" + a.code() + "\"")
                .contains("href=\"/app/subscriptions/" + subA + "\"").contains("href=\"/app/onboarding/" + onbA.code() + "\"");
        // simulated marker on gateway payments only
        assertThat(page(web, "/app/payments?q=" + a2)).contains("data-field=\"simulated\"");
        assertThat(page(web, "/app/payments?q=" + a1)).doesNotContain("data-field=\"simulated\"");

        // detail: links, invalid and unknown ids
        String detail = page(web, "/app/payments/" + paymentId(a1));
        assertThat(detail).contains("href=\"/app/schools/" + a.code() + "\"").contains("href=\"/app/subscriptions/" + subA + "\"")
                .contains("href=\"/app/onboarding/" + onbA.code() + "\"").contains("UTR-" + tag + "-1");
        assertThat(page(web, "/app/payments/" + paymentId(b1))).contains("data-field=\"no-subscription\"").contains("data-field=\"no-onboarding\"");
        assertThat(mvc.perform(get("/app/payments/not-a-uuid").session(web)).andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mvc.perform(get("/app/payments/" + UUID.randomUUID()).session(web)).andReturn().getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    @DisplayName("Directory paging: fixed page sizes, stable order with a transaction-code tie-breaker")
    void paging() throws Exception {
        School s = school("PG" + shortId());
        Instant same = Instant.parse("2026-04-01T06:00:00Z");
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            codes.add(payment(s.id(), null, null, "MANUAL", "INITIATED", "50.00", same, null, null, null));
        }
        MockHttpSession web = webLogin(admin);
        List<String> first = rows(web, "/app/payments?school=" + s.code() + "&size=10");
        List<String> second = rows(web, "/app/payments?school=" + s.code() + "&size=10&page=1");
        assertThat(first).hasSize(10);
        assertThat(second).hasSize(2);
        List<String> all = new ArrayList<>(first);
        all.addAll(second);
        // every row initiated at the same instant: ties are broken by transaction code, so pages never overlap
        assertThat(all).containsExactlyElementsOf(codes.stream().sorted(java.util.Comparator.reverseOrder()).toList());
        assertThat(page(web, "/app/payments?school=" + s.code() + "&size=10")).contains("Page 1 of 2");
        // unsupported page sizes fall back to 20
        assertThat(rows(web, "/app/payments?school=" + s.code() + "&size=1000")).hasSize(12);
        assertThat(rows(web, "/app/payments?school=" + s.code() + "&size=10&page=-3")).isEqualTo(first);
    }

    // ================================================================== data protection

    @Test
    @DisplayName("Data protection: callback contents, idempotency key, notes, signatures, client IP and correlation id never reach the views or HTML; confirmer shown by name")
    void sensitiveFieldsNeverShown() throws Exception {
        String m = "MARK" + shortId().toUpperCase();
        School s = school("DP" + shortId());
        PlatformUser confirmer = user(PlatformRole.PLATFORM_STAFF, null);
        String callback = "{\"confirmedBy\":\"" + confirmer.getId() + "\",\"notes\":\"NOTE-" + m + "\",\"referenceNumber\":\"UTR-" + m
                + "\",\"razorpay_signature\":\"SIG-" + m + "\",\"payload\":{\"secret\":\"PAYLOAD-" + m + "\"},"
                + "\"_events\":[{\"status\":\"SUCCESS\",\"payload\":{\"x\":\"EVENT-" + m + "\"}}]}";
        String code = payment(s.id(), null, null, "MANUAL", "SUCCESS", "1180.00", Instant.now(), "REF-" + shortId(), null, callback);
        UUID id = paymentId(code);
        String idem = jdbc.queryForObject("SELECT idempotency_key FROM payment_transaction WHERE id = ?", String.class, id);
        write("INSERT INTO audit_log (entity_type, entity_id, action, old_value, new_value, performed_by, performed_by_type, correlation_id, ip_address, created_at) "
                        + "VALUES ('PAYMENT_TRANSACTION', ?, 'CREATE', NULL, CAST(? AS jsonb), ?, 'PLATFORM_USER', ?, '203.0.113.77', NOW() - INTERVAL '1 minute')",
                id, "{\"transactionCode\":\"" + code + "\",\"status\":\"INITIATED\",\"idempotencyKey\":\"AUDIDEM-" + m + "\"}", admin.getId(), "CORR-" + m);
        write("INSERT INTO audit_log (entity_type, entity_id, action, old_value, new_value, performed_by, performed_by_type, correlation_id, ip_address) "
                        + "VALUES ('PAYMENT_TRANSACTION', ?, 'STATUS_CHANGE', '{\"status\":\"INITIATED\"}', CAST(? AS jsonb), ?, 'PLATFORM_USER', ?, '198.51.100.9')",
                id, "{\"status\":\"SUCCESS\",\"source\":\"MANUAL_CONFIRMATION\",\"reason\":\"Cheque cleared\",\"reference\":\"AUDREF-" + m
                        + "\",\"notes\":\"AUDNOTE-" + m + "\"}", confirmer.getId(), "CORR2-" + m);
        write("INSERT INTO audit_log (entity_type, entity_id, action, new_value, performed_by_type) "
                + "VALUES ('PAYMENT_TRANSACTION', ?, 'STATUS_CHANGE', '{\"status\":\"REFUNDED\",\"source\":\"GATEWAY_WEBHOOK\"}', 'SYSTEM')", id);

        // view models: nothing of the above is even carried
        PaymentManagementViews.Detail d = as(admin, () -> payments.payment(id)).orElseThrow();
        String rows = as(admin, () -> payments.payments(new PaymentManagementViews.Criteria(code, null, null, null, null, null),
                PageRequest.of(0, 10))).getContent().toString();
        for (String view : List.of(d.toString(), rows)) {
            assertThat(view).doesNotContain(m).doesNotContain(idem).doesNotContain("203.0.113.77").doesNotContain("198.51.100.9");
        }
        assertThat(d.confirmedByName()).isEqualTo(confirmer.getFullName());
        assertThat(d.history()).extracting(PaymentManagementViews.HistoryEntry::actorName)
                .containsExactly("System", confirmer.getFullName(), admin.getFullName());

        MockHttpSession web = webLogin(admin);
        for (String path : List.of("/app/payments/" + id, "/app/payments?q=" + code)) {
            String html = page(web, path);
            assertThat(html).as(path).doesNotContain(m).doesNotContain(idem).doesNotContain("203.0.113.77")
                    .doesNotContain("198.51.100.9").doesNotContain("confirmedBy").doesNotContain("_events");
        }
        String html = page(web, "/app/payments/" + id);
        assertThat(html).contains("data-field=\"confirmed-by\">" + confirmer.getFullName() + "<")
                .contains("Manual confirmation").contains("Cheque cleared").contains("Gateway webhook")
                .contains("Initiated → Success").contains("· System");
        // a gateway payment has no confirmer line; an older payment without audit rows says so
        String gw = payment(s.id(), null, null, "RAZORPAY", "INITIATED", "10.00", Instant.now(), null, "order_" + m.toLowerCase(), null);
        String gwHtml = page(web, "/app/payments/" + paymentId(gw));
        assertThat(gwHtml).doesNotContain("data-field=\"confirmed-by\"").contains("No history recorded for this payment")
                .contains("data-field=\"simulated-note\"");
        // Phase 2: the only payment forms are the approved operations; for this successful payment, viewed by an
        // administrator, that is the refund form alone (no confirmation or cancellation of a settled payment)
        assertThat(html.split("method=\"post\" action=\"/app/payments", -1).length - 1).isEqualTo(1);
        assertThat(html).contains("method=\"post\" action=\"/app/payments/" + id + "/refund\"")
                .doesNotContain("/app/payments/" + id + "/confirm").doesNotContain("/app/payments/" + id + "/cancel");
    }

    // ================================================================== performance

    @Test
    @DisplayName("Directory statement count is the same for 2 and 20 rows, each with its own school, subscription and application")
    void statementCountIndependentOfRows() throws Exception {
        String few = "nqa" + shortId();
        String many = "nqb" + shortId();
        for (int i = 0; i < 2; i++) {
            School s = school(few);
            payment(s.id(), subscription(s.id()), onboarding(s.id()).id(), "MANUAL", "SUCCESS", "10.00", Instant.now(), null, null, null);
        }
        for (int i = 0; i < 20; i++) {
            School s = school(many);
            payment(s.id(), subscription(s.id()), onboarding(s.id()).id(), "MANUAL", "SUCCESS", "10.00", Instant.now(), null, null, null);
        }
        MockHttpSession web = webLogin(admin);
        Statistics stats = masterEmf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            statements(stats, web, few, 2);
            long two = statements(stats, web, few, 2);
            long twenty = statements(stats, web, many, 20);
            System.out.println("[payment directory] statements for 2 rows: " + two + ", for 20 rows: " + twenty);
            assertThat(twenty).as("directory statements for 20 rows vs 2").isEqualTo(two);
        } finally {
            stats.setStatisticsEnabled(false);
        }
    }

    private long statements(Statistics stats, MockHttpSession web, String schoolTag, int expectedRows) throws Exception {
        stats.clear();
        List<String> found = rows(web, "/app/payments?q=" + schoolTag + "&size=50");
        assertThat(found).hasSize(expectedRows);
        return stats.getPrepareStatementCount();
    }

    // ================================================================== fixtures

    private record School(UUID id, String code, String name) {
    }

    private record Onb(UUID id, String code) {
    }

    private School school(String tag) {
        UUID id = UUID.randomUUID();
        String code = "PMS" + id.toString().substring(0, 8).toUpperCase();
        String name = "Payment School " + tag + " " + code;
        write("INSERT INTO school (id, school_code, school_name, email, status) VALUES (?, ?, ?, ?, 'ACTIVE')",
                id, code, name, code.toLowerCase() + "@school.test");
        return new School(id, code, name);
    }

    /** A cancelled subscription (so a school can hold several), inserted directly. */
    private UUID subscription(UUID schoolId) {
        UUID id = UUID.randomUUID();
        write("INSERT INTO school_subscription (id, subscription_code, school_id, plan_id, plan_code, plan_version, start_date, "
                        + "end_date, billing_cycle, base_amount, discount_amount, tax_amount, final_amount, currency, status, auto_renew) "
                        + "SELECT ?, ?, ?, id, plan_code, version, CURRENT_DATE - 20, CURRENT_DATE + 10, billing_cycle, base_price, 0, 0, "
                        + "base_price, currency, 'CANCELLED', false FROM subscription_plan WHERE id = ?",
                id, "SUB-PM-" + shortId().toUpperCase(), schoolId, planId);
        return id;
    }

    private Onb onboarding(UUID schoolId) {
        UUID id = UUID.randomUUID();
        String code = "ONB-PM" + shortId().toUpperCase();
        write("INSERT INTO school_onboarding (id, onboarding_code, school_id, status) VALUES (?, ?, ?, 'VERIFIED')", id, code, schoolId);
        return new Onb(id, code);
    }

    private String payment(UUID schoolId, UUID subscriptionId, UUID onboardingId, String provider, String status, String amount,
                           Instant initiatedAt, String providerTxnId, String providerOrderId, String callbackJson) {
        String code = "TXN-PM" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
        write("INSERT INTO payment_transaction (transaction_code, school_id, subscription_id, onboarding_id, amount, currency, status, "
                        + "payment_provider, provider_transaction_id, provider_order_id, idempotency_key, initiated_at, completed_at, raw_callback) "
                        + "VALUES (?, ?, ?, ?, ?, 'INR', ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))",
                code, schoolId, subscriptionId, onboardingId, new BigDecimal(amount), status, provider, providerTxnId, providerOrderId,
                "IDEM-PM-" + UUID.randomUUID(), java.sql.Timestamp.from(initiatedAt),
                "SUCCESS".equals(status) ? java.sql.Timestamp.from(initiatedAt.plusSeconds(60)) : null, callbackJson);
        return code;
    }

    private UUID paymentId(String code) {
        return jdbc.queryForObject("SELECT id FROM payment_transaction WHERE transaction_code = ?", UUID.class, code);
    }

    private PlatformUser user(PlatformRole role, UUID schoolId) {
        String id = shortId();
        UUID school = role.getScope().isSchoolBound() && schoolId == null ? school("USR").id() : schoolId;
        PlatformUser user = new PlatformUser("USR-PM-" + id.toUpperCase(), role.name().toLowerCase() + "-" + id + "@payments.test",
                passwordHash, "Test", role.name() + id, "+919800000000", role, school);
        return userRepository.save(user);
    }

    private void override(PlatformUser user, String permissionCode, String effect) {
        write("INSERT INTO user_permission_override (user_id, permission_id, effect, reason) "
                + "SELECT ?, id, ?, 'Step 3.9 Phase 1 test' FROM access_permission WHERE permission_code = ?", user.getId(), effect, permissionCode);
        effectiveAccessService.evict(user.getId());
    }

    private String token(PlatformUser user) {
        UUID sessionId = sessionService.open(user, null, Instant.now().plus(Duration.ofHours(1))).getId();
        return jwtTokenProvider.generateAccessToken(user.getId(), user.getEmail(), user.getUserCode(),
                user.getPlatformRole().name(), user.getSchoolId(), null, sessionId);
    }

    private int rest(String path, String bearer) throws Exception {
        return mvc.perform(get(path).header("Authorization", "Bearer " + bearer)).andReturn().getResponse().getStatus();
    }

    private MockHttpSession webLogin(PlatformUser user) throws Exception {
        MvcResult r = mvc.perform(post("/login").with(csrf()).param("email", user.getEmail()).param("password", PASSWORD)).andReturn();
        assertThat(r.getResponse().getRedirectedUrl()).as("login of " + user.getEmail()).isEqualTo("/app");
        return (MockHttpSession) r.getRequest().getSession(false);
    }

    private String page(MockHttpSession web, String path) throws Exception {
        // a URI is sent as written (a String URL would be encoded again, turning "%20" into a literal "%20")
        MvcResult r = mvc.perform(get(java.net.URI.create(path)).session(web)).andReturn();
        assertThat(r.getResponse().getStatus()).as(path).isEqualTo(200);
        return r.getResponse().getContentAsString();
    }

    private List<String> rows(MockHttpSession web, String path) throws Exception {
        Matcher matcher = ROW.matcher(page(web, path));
        List<String> codes = new ArrayList<>();
        while (matcher.find()) {
            codes.add(matcher.group(1));
        }
        return codes;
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

    private void write(String sql, Object... args) {
        tx.executeWithoutResult(s -> jdbc.update(sql, args));
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
