package com.vidya.integration.payments;

import com.jayway.jsonpath.JsonPath;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.reporting.PaymentReconciliationService;
import com.vidya.master.payment.reporting.PaymentReportService;
import com.vidya.master.payment.reporting.PaymentReportViews.CurrencySummary;
import com.vidya.master.payment.reporting.PaymentReportViews.RefundRow;
import com.vidya.master.payment.reporting.PaymentReportViews.ReportFilter;
import com.vidya.master.payment.reporting.PaymentReportViews.SchoolRow;
import com.vidya.master.payment.reporting.PaymentReportViews.SnapshotRow;
import com.vidya.master.payment.reporting.PaymentReportViews.Summary;
import com.vidya.master.payment.reporting.ReconciliationViews.Counts;
import com.vidya.master.payment.reporting.ReconciliationViews.Criteria;
import com.vidya.master.payment.reporting.ReconciliationViews.ExceptionRow;
import com.vidya.master.payment.reporting.ReconciliationViews.ExceptionType;
import com.vidya.master.payment.reporting.ReconciliationViews.Severity;
import com.vidya.master.payment.reporting.ReconciliationViews.Sort;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.PlanTier;
import com.vidya.master.subscription.management.PlanManagementViews.PlanTerms;
import com.vidya.master.subscription.management.PlatformPlanManagementService;
import com.vidya.security.access.service.EffectiveAccessService;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.repository.PlatformUserRepository;
import com.vidya.security.service.PlatformUserDetailsService;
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
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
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
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * Step 3.9 Phase 3: payment reports, CSV exports, payment histories and the reconciliation report against PostgreSQL and
 * Redis containers, through the real security chain (sign-in, permissions and overrides from the database, method
 * security on the web handlers and on the services). Also the audit-only webhook corrections B1, B2 and B5 end to end.
 * Every row is created by the test; each test uses its own schools and/or date window so tests do not see each other's
 * data.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@Testcontainers
class PaymentReportingPostgresIntegrationTest {

    private static final String PASSWORD = "Password@123";
    private static final String RZP_WEBHOOK_SECRET = "rzp_p3_webhook";
    private static final Pattern PAYMENT_ROW = Pattern.compile("data-payment=\"([^\"]+)\"");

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
        r.add("vidya.security.jwt.secret", () -> "step-3-9-payment-reporting-integration-secret-256-bits!!!");
        r.add("vidya.payment.razorpay.webhook-secret", () -> RZP_WEBHOOK_SECRET);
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
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private PlatformUserRepository userRepository;
    @Autowired private EffectiveAccessService effectiveAccessService;
    @Autowired private PlatformUserDetailsService userDetailsService;
    @Autowired private PlatformPlanManagementService plans;
    @Autowired private PaymentReportService reports;
    @Autowired private PaymentReconciliationService reconciliation;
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
            planId = as(admin, () -> plans.createPlan("PR_" + shortId().toUpperCase(), new PlanTerms("Plan 1000", "Test plan",
                    BillingCycle.MONTHLY, new BigDecimal("1000.00"), "INR", 0, PlanTier.PRO, LocalDate.now(), List.of())));
            Long v = jdbc.queryForObject("SELECT version_lock FROM subscription_plan WHERE id = ?", Long.class, planId);
            as(admin, () -> plans.publish(planId, v == null ? 0 : v, false));
        }
    }

    // ================================================================== security

    @Test
    @DisplayName("Access: PAYMENT_READ on a platform account only, for pages, exports and histories; overrides cannot lift school or community accounts in")
    void accessRules() throws Exception {
        School school = school("ACC");
        UUID sub = subscription(school.id(), "CANCELLED");
        Onb onb = onboarding(school.id(), "VERIFIED");
        String code = pay(school.id(), sub, onb.id(), "MANUAL", "SUCCESS", "777.00", "INR", Instant.now().minusSeconds(600), null, null);

        PlatformUser staffWith = user(PlatformRole.PLATFORM_STAFF, null);
        override(staffWith, "PAYMENT_READ", "GRANT");
        PlatformUser staffWithout = user(PlatformRole.PLATFORM_STAFF, null);
        PlatformUser owner = user(PlatformRole.SCHOOL_OWNER, school.id());
        override(owner, "PAYMENT_READ", "GRANT");
        PlatformUser community = user(PlatformRole.COMMUNITY_ADMIN, null);
        override(community, "PAYMENT_READ", "GRANT");
        assertThat(effectiveAccessService.resolveFresh(community).hasPermission("PAYMENT_READ")).isTrue();
        assertThat(effectiveAccessService.resolveFresh(owner).hasPermission("PAYMENT_READ")).isTrue();
        assertThat(effectiveAccessService.resolveFresh(staffWithout).hasPermission("PAYMENT_READ")).isFalse();

        List<String> pages = List.of("/app/payments/reports", "/app/payments/reports?view=snapshot",
                "/app/payments/reports?view=providers", "/app/payments/reports?view=schools", "/app/payments/reports?view=refunds",
                "/app/payments/reports/subscriptions/" + sub, "/app/payments/reports/onboarding/" + onb.code(),
                "/app/payments/reconciliation", "/app/payments/reconciliation?school=" + school.code());
        List<String> exports = List.of("/app/payments/reports/export/summary", "/app/payments/reports/export/providers",
                "/app/payments/reports/export/schools", "/app/payments/reports/export/refunds");

        for (PlatformUser allowed : List.of(admin, staffWith)) {
            MockHttpSession web = webLogin(allowed);
            for (String path : pages) {
                page(web, path);
            }
            for (String path : exports) {
                MvcResult r = mvc.perform(get(path).session(web)).andReturn();
                assertThat(r.getResponse().getStatus()).as(path).isEqualTo(200);
                assertThat(r.getResponse().getContentType()).startsWith("text/csv");
            }
            assertThat(page(web, "/app/payments/reports/subscriptions/" + sub)).contains(code);
        }
        for (PlatformUser denied : List.of(staffWithout, owner, community)) {
            MockHttpSession web = webLogin(denied);
            for (String path : concat(pages, exports)) {
                MvcResult r = mvc.perform(get(java.net.URI.create(path)).session(web)).andReturn();
                assertThat(r.getResponse().getStatus()).as(denied.getPlatformRole() + " " + path).isEqualTo(403);
                assertThat(r.getResponse().getContentAsString()).doesNotContain(code).doesNotContain("777.00")
                        .doesNotContain(school.name());
                assertThat(r.getResponse().getHeader("Content-Disposition")).isNull();
            }
        }
        // signed out: sent to sign in
        for (String path : List.of("/app/payments/reports", "/app/payments/reports/export/summary", "/app/payments/reconciliation")) {
            assertThat(mvc.perform(get(path)).andReturn().getResponse().getRedirectedUrl()).as(path).endsWith("/login");
        }
        // the services refuse on their own too
        assertThatThrownBy(() -> as(community, () -> reports.summary(ReportFilter.none()))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> as(owner, () -> reports.refunds(ReportFilter.none(), PageRequest.of(0, 5))))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> as(owner, () -> reports.subscriptionHistory(sub))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> as(staffWithout, () -> reconciliation.exceptions(criteria(null, school.id(), 24), Sort.SEVERITY,
                PageRequest.of(0, 5)))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> as(community, () -> reconciliation.counts(criteria(null, null, 24)))).isInstanceOf(AccessDeniedException.class);
        // no POST route exists on the report pages
        MockHttpSession web = webLogin(admin);
        assertThat(mvc.perform(post("/app/payments/reports").with(csrf()).session(web)).andReturn().getResponse().getStatus())
                .isIn(404, 405);
        assertThat(mvc.perform(post("/app/payments/reconciliation").with(csrf()).session(web)).andReturn().getResponse().getStatus())
                .isIn(404, 405);
    }

    // ================================================================== R1 / R2 / snapshot / R6

    @Test
    @DisplayName("Flow report: gross includes refunded, refunds dated by audit (updated_at only as fallback), net, IST bounds, currencies, actual vs simulated")
    void flowCalculations() throws Exception {
        School s = school("FLOW");
        UUID sid = s.id();
        // March 2026 (IST) activity
        String m1 = pay(sid, null, null, "MANUAL", "SUCCESS", "1000.00", "INR", t("2026-03-01T04:00:00Z"), t("2026-03-01T05:00:00Z"), null);
        String m2 = pay(sid, null, null, "MANUAL", "REFUNDED", "500.00", "INR", t("2026-03-02T04:00:00Z"), t("2026-03-02T05:00:00Z"), null);
        updatedAt(m2, t("2026-03-03T00:00:00Z"));
        refundAudit(m2, t("2026-04-05T06:00:00Z"), "MAN-REFUND-M2", "BANK-SECRET-REF-M2");
        String m3 = pay(sid, null, null, "MANUAL", "REFUNDED", "200.00", "INR", t("2026-03-03T04:00:00Z"), t("2026-03-03T05:00:00Z"), null);
        updatedAt(m3, t("2026-03-20T06:00:00Z")); // no audit entry: fallback
        String g1 = pay(sid, null, null, "RAZORPAY", "SUCCESS", "3000.00", "INR", t("2026-03-03T04:00:00Z"), t("2026-03-03T05:00:00Z"), "order_" + shortId());
        String g2 = pay(sid, null, null, "RAZORPAY", "REFUNDED", "700.00", "INR", t("2026-03-04T04:00:00Z"), t("2026-03-04T05:00:00Z"), "order_" + shortId());
        refundAudit(g2, t("2026-03-05T06:00:00Z"), "rfnd_rzp_g2", null);
        pay(sid, null, null, "CASHFREE", "FAILED", "50.00", "INR", t("2026-03-06T04:00:00Z"), t("2026-03-06T05:00:00Z"), "cf_" + shortId());
        pay(sid, null, null, "MANUAL", "CANCELLED", "80.00", "INR", t("2026-03-07T04:00:00Z"), t("2026-03-07T05:00:00Z"), null);
        pay(sid, null, null, "MANUAL", "INITIATED", "90.00", "INR", t("2026-03-08T04:00:00Z"), null, null);
        pay(sid, null, null, "RAZORPAY", "PENDING", "60.00", "INR", t("2026-02-20T04:00:00Z"), null, "order_" + shortId());
        pay(sid, null, null, "MANUAL", "SUCCESS", "10.00", "USD", t("2026-03-09T04:00:00Z"), t("2026-03-09T05:00:00Z"), null);
        // IST day boundary: 18:29:59Z on 31 March is still March in India, 18:30:00Z is 1 April
        pay(sid, null, null, "MANUAL", "SUCCESS", "7.00", "INR", t("2026-03-31T17:29:59Z"), t("2026-03-31T18:29:59Z"), null);
        pay(sid, null, null, "MANUAL", "SUCCESS", "11.00", "INR", t("2026-03-31T17:30:00Z"), t("2026-03-31T18:30:00Z"), null);

        ReportFilter march = new ReportFilter(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31), sid, null, null);
        Summary sm = as(admin, () -> reports.summary(march));
        assertThat(sm.gatewaysLive()).isFalse();
        assertThat(sm.currencies()).extracting(CurrencySummary::currency).containsExactly("INR", "USD");
        CurrencySummary inr = sm.currencies().get(0);
        // actual (manual)
        assertMoney(inr.actual().initiated(), 7, "1888.00");     // m1 m2 m3 cancelled initiated 7 11
        assertMoney(inr.actual().gross(), 4, "1707.00");         // m1 m2 m3 7 (11 is April in IST)
        assertMoney(inr.actual().refunded(), 1, "200.00");       // m3 by fallback; m2's refund is in April
        assertThat(inr.actual().net()).isEqualByComparingTo("1507.00");
        assertMoney(inr.actual().failed(), 0, "0");
        assertMoney(inr.actual().cancelled(), 1, "80.00");
        assertMoney(inr.actual().open(), 1, "90.00");
        // simulated (gateways)
        assertMoney(inr.simulated().initiated(), 3, "3750.00");
        assertMoney(inr.simulated().gross(), 2, "3700.00");
        assertMoney(inr.simulated().refunded(), 1, "700.00");
        assertThat(inr.simulated().net()).isEqualByComparingTo("3000.00");
        assertMoney(inr.simulated().failed(), 1, "50.00");
        assertMoney(inr.simulated().open(), 0, "0");             // the pending one was initiated in February
        // USD never mixed with INR
        assertMoney(sm.currencies().get(1).actual().gross(), 1, "10.00");
        assertThat(sm.currencies().get(1).simulated().isZero()).isTrue();
        // provider breakdown
        assertThat(sm.providers()).extracting(p -> p.provider() + ":" + p.currency() + ":" + p.actual())
                .containsExactlyInAnyOrder("CASHFREE:INR:false", "MANUAL:INR:true", "RAZORPAY:INR:false", "MANUAL:USD:true");
        assertThat(sm.providers().stream().filter(p -> p.provider() == PaymentProvider.RAZORPAY).findFirst().orElseThrow()
                .figures().gross().amount()).isEqualByComparingTo("3700.00");

        // April: m2's refund lands here, the 11.00 collection too; net is negative
        Summary april = as(admin, () -> reports.summary(new ReportFilter(LocalDate.of(2026, 4, 1), LocalDate.of(2026, 4, 30), sid, null, null)));
        CurrencySummary aprInr = april.currencies().get(0);
        assertMoney(aprInr.actual().gross(), 1, "11.00");
        assertMoney(aprInr.actual().refunded(), 1, "500.00");
        assertThat(aprInr.actual().net()).isEqualByComparingTo("-489.00");

        // filters: currency and provider
        Summary usd = as(admin, () -> reports.summary(new ReportFilter(null, null, sid, null, "USD")));
        assertThat(usd.currencies()).extracting(CurrencySummary::currency).containsExactly("USD");
        Summary rzp = as(admin, () -> reports.summary(new ReportFilter(null, null, sid, PaymentProvider.RAZORPAY, null)));
        assertThat(rzp.providers()).extracting(p -> p.provider()).containsOnly(PaymentProvider.RAZORPAY);
        assertThat(rzp.currencies().get(0).actual().isZero()).isTrue();

        // status snapshot: by initiation time, current status
        List<SnapshotRow> snap = as(admin, () -> reports.snapshot(march));
        assertThat(snap).extracting(r -> r.currency() + ":" + r.status() + ":" + r.actual().count() + ":" + r.simulated().count())
                .contains("INR:SUCCESS:3:1", "INR:REFUNDED:2:1", "INR:CANCELLED:1:0", "INR:INITIATED:1:0", "INR:FAILED:0:1",
                        "USD:SUCCESS:1:0")
                .noneMatch(x -> x.startsWith("INR:PENDING"));
        List<SnapshotRow> feb = as(admin, () -> reports.snapshot(new ReportFilter(LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 28), sid, null, null)));
        assertThat(feb).extracting(r -> r.status() + ":" + r.simulated().count()).containsExactly("PENDING:1");

        // refunds: one row per refunded payment, dated by audit, fallback flagged, offline reference only as yes/no
        Page<RefundRow> refunds = as(admin, () -> reports.refunds(new ReportFilter(null, null, sid, null, null), PageRequest.of(0, 10)));
        assertThat(refunds.getContent()).extracting(RefundRow::transactionCode).containsExactly(m2, m3, g2);
        RefundRow r2 = refunds.getContent().get(0);
        assertThat(r2.refundedAt()).isEqualTo(t("2026-04-05T06:00:00Z"));
        assertThat(r2.refundTimeFromAudit()).isTrue();
        assertThat(r2.refundId()).isEqualTo("MAN-REFUND-M2");
        assertThat(r2.offlineReferenceRecorded()).isTrue();
        assertThat(r2.actual()).isTrue();
        RefundRow r3 = refunds.getContent().get(1);
        assertThat(r3.refundTimeFromAudit()).isFalse();
        assertThat(r3.refundedAt()).isEqualTo(t("2026-03-20T06:00:00Z"));
        assertThat(r3.offlineReferenceRecorded()).isFalse();
        assertThat(refunds.getContent().get(2).actual()).as("simulated gateway refund").isFalse();
        assertThat(as(admin, () -> reports.refundTotals(march))).singleElement().satisfies(tot -> {
            assertMoney(tot.actual(), 1, "200.00");
            assertMoney(tot.simulated(), 1, "700.00");
        });

        // pages and exports show the same figures, never the offline reference value or internal ids
        MockHttpSession web = webLogin(admin);
        String q = "from=2026-03-01&to=2026-03-31&school=" + s.code();
        String summaryPage = page(web, "/app/payments/reports?" + q);
        assertThat(summaryPage).contains("INR 1,707.00").contains("INR 1,507.00").contains("INR 3,700.00").contains("Simulated")
                .contains("USD 10.00").doesNotContain(sid.toString());
        String refundsPage = page(web, "/app/payments/reports?view=refunds&school=" + s.code());
        assertThat(rows(refundsPage)).containsExactly(m2, m3, g2);
        assertThat(refundsPage).contains("MAN-REFUND-M2").contains("Recorded").contains("Not recorded")
                .doesNotContain("BANK-SECRET-REF-M2");

        String summaryCsv = csv(web, "/app/payments/reports/export/summary?" + q, "payment-summary.csv");
        assertThat(summaryCsv).startsWith("﻿period_from,period_to,currency,money_type,metric,count,amount")
                .contains("2026-03-01,2026-03-31,INR,ACTUAL,gross_collected,4,1707.00")
                .contains("2026-03-01,2026-03-31,INR,ACTUAL,refunded,1,200.00")
                .contains("2026-03-01,2026-03-31,INR,ACTUAL,net_collected,,1507.00")
                .contains("2026-03-01,2026-03-31,INR,SIMULATED,gross_collected,2,3700.00")
                .contains("2026-03-01,2026-03-31,INR,SIMULATED,refunded,1,700.00")
                .contains("2026-03-01,2026-03-31,USD,ACTUAL,gross_collected,1,10.00");
        String providersCsv = csv(web, "/app/payments/reports/export/providers?" + q, "payment-providers.csv");
        assertThat(providersCsv).contains(",RAZORPAY,INR,SIMULATED,").contains(",MANUAL,INR,ACTUAL,").contains(",MANUAL,USD,ACTUAL,");
        String refundsCsv = csv(web, "/app/payments/reports/export/refunds?school=" + s.code(), "payment-refunds.csv");
        assertThat(refundsCsv).contains(m2 + "," + s.code()).contains(",MAN-REFUND-M2,YES").contains(",LAST_UPDATE,,NO")
                .contains(",rfnd_rzp_g2,N/A").doesNotContain("BANK-SECRET-REF-M2");
        for (String body : List.of(summaryCsv, providersCsv, refundsCsv, summaryPage, refundsPage)) {
            assertThat(body).doesNotContain(sid.toString()).doesNotContain("IDEM-PR-").doesNotContain("raw_callback");
        }
    }

    @Test
    @DisplayName("School breakdown: per school and currency, actual vs simulated apart, sorted by gross, paged; histories R4/R5")
    void schoolBreakdownAndHistories() throws Exception {
        String tag = "SB" + shortId();
        School a = school(tag + " Alpha");
        School b = school(tag + " Beta");
        School c = school(tag + " Gamma");
        // a window used by no other test: November 2031
        pay(a.id(), null, null, "MANUAL", "SUCCESS", "300.00", "INR", t("2031-11-02T04:00:00Z"), t("2031-11-02T05:00:00Z"), null);
        pay(a.id(), null, null, "MANUAL", "SUCCESS", "5.00", "USD", t("2031-11-02T04:00:00Z"), t("2031-11-02T05:00:00Z"), null);
        pay(b.id(), null, null, "MANUAL", "SUCCESS", "100.00", "INR", t("2031-11-03T04:00:00Z"), t("2031-11-03T05:00:00Z"), null);
        pay(b.id(), null, null, "RAZORPAY", "SUCCESS", "900.00", "INR", t("2031-11-03T04:00:00Z"), t("2031-11-03T05:00:00Z"), "order_" + shortId());
        String cRefund = pay(c.id(), null, null, "MANUAL", "REFUNDED", "200.00", "INR", t("2031-11-04T04:00:00Z"), t("2031-11-04T05:00:00Z"), null);
        refundAudit(cRefund, t("2031-11-10T04:00:00Z"), "MAN-REFUND-C", null);

        ReportFilter nov = new ReportFilter(LocalDate.of(2031, 11, 1), LocalDate.of(2031, 11, 30), null, null, null);
        Page<SchoolRow> byActual = as(admin, () -> reports.schools(nov, "actual", false, PageRequest.of(0, 10)));
        assertThat(byActual.getTotalElements()).isEqualTo(4);
        assertThat(byActual.getContent()).extracting(r -> r.school().code() + ":" + r.currency())
                .containsExactly(a.code() + ":INR", c.code() + ":INR", b.code() + ":INR", a.code() + ":USD");
        SchoolRow bRow = byActual.getContent().get(2);
        assertMoney(bRow.actualGross(), 1, "100.00");
        assertMoney(bRow.simulatedGross(), 1, "900.00");
        SchoolRow cRow = byActual.getContent().get(1);
        assertMoney(cRow.actualGross(), 1, "200.00");
        assertMoney(cRow.actualRefunded(), 1, "200.00");
        assertThat(cRow.actualNet()).isEqualByComparingTo("0.00");
        Page<SchoolRow> bySimulated = as(admin, () -> reports.schools(nov, "simulated", false, PageRequest.of(0, 10)));
        assertThat(bySimulated.getContent().get(0).school().code()).isEqualTo(b.code());
        Page<SchoolRow> byName = as(admin, () -> reports.schools(nov, "school", true, PageRequest.of(0, 10)));
        assertThat(byName.getContent()).extracting(r -> r.school().name()).isSorted();
        // paging
        Page<SchoolRow> p0 = as(admin, () -> reports.schools(nov, "actual", false, PageRequest.of(0, 3)));
        Page<SchoolRow> p1 = as(admin, () -> reports.schools(nov, "actual", false, PageRequest.of(1, 3)));
        assertThat(p0.getContent()).hasSize(3);
        assertThat(p1.getContent()).hasSize(1);
        assertThat(p0.getTotalPages()).isEqualTo(2);

        MockHttpSession web = webLogin(admin);
        String html = page(web, "/app/payments/reports?view=schools&from=2031-11-01&to=2031-11-30");
        assertThat(html).contains(a.name()).contains(b.name()).contains("INR 900.00").contains("USD 5.00")
                .contains("href=\"/app/schools/" + a.code() + "\"");
        String csv = csv(web, "/app/payments/reports/export/schools?from=2031-11-01&to=2031-11-30", "payment-schools.csv");
        assertThat(csv.lines().count()).isEqualTo(5);
        assertThat(csv).contains(b.code() + ",Payment School " + tag + " Beta " + b.code() + ",INR,1,100.00,0,0.00,100.00,1,900.00")
                .doesNotContain(a.id().toString());

        // R4 / R5
        UUID sub = subscription(a.id(), "CANCELLED");
        Onb onb = onboarding(a.id(), "PAYMENT_PENDING");
        String h1 = pay(a.id(), sub, onb.id(), "MANUAL", "CANCELLED", "1000.00", "INR", t("2031-10-01T04:00:00Z"), t("2031-10-01T06:00:00Z"), null);
        String h2 = pay(a.id(), sub, onb.id(), "MANUAL", "REFUNDED", "1000.00", "INR", t("2031-10-02T04:00:00Z"), t("2031-10-02T06:00:00Z"), null);
        refundAudit(h2, t("2031-10-05T04:00:00Z"), "MAN-REFUND-H2", null);
        var subHistory = as(admin, () -> reports.subscriptionHistory(sub)).orElseThrow();
        assertThat(subHistory.lines()).extracting(l -> l.transactionCode()).containsExactly(h2, h1);
        assertThat(subHistory.lines().get(0).refundedAt()).isEqualTo(t("2031-10-05T04:00:00Z"));
        assertThat(subHistory.lines().get(1).refundedAt()).isNull();
        var onbHistory = as(admin, () -> reports.onboardingHistory(onb.code().toLowerCase())).orElseThrow();
        assertThat(onbHistory.lines()).extracting(l -> l.transactionCode()).containsExactly(h2, h1);
        assertThat(as(admin, () -> reports.subscriptionHistory(UUID.randomUUID()))).isEmpty();
        String historyPage = page(web, "/app/payments/reports/onboarding/" + onb.code());
        assertThat(rows(historyPage)).containsExactly(h2, h1);
        assertThat(mvc.perform(get("/app/payments/reports/subscriptions/not-a-uuid").session(web)).andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mvc.perform(get("/app/payments/reports/onboarding/NOPE-" + shortId()).session(web)).andReturn().getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    @DisplayName("Invalid filters: bad dates, reversed range, unknown school, bad currency/provider/view/export are handled without 5xx")
    void invalidFilters() throws Exception {
        MockHttpSession web = webLogin(admin);
        assertThat(page(web, "/app/payments/reports?from=2026-13-45")).contains("data-field=\"date-error\"");
        assertThat(page(web, "/app/payments/reports?from=1999-01-01")).contains("data-field=\"date-error\"");
        assertThat(page(web, "/app/payments/reports?from=2026-05-02&to=2026-05-01")).contains("start date was after the end date");
        assertThat(page(web, "/app/payments/reports?school=NOPE" + shortId())).contains("data-field=\"school-error\"")
                .contains("No payment activity in this period.");
        assertThat(page(web, "/app/payments/reports?school=%3Cscript%3E")).contains("data-field=\"school-error\"").contains("&lt;script&gt;");
        assertThat(page(web, "/app/payments/reports?currency=RUPEES")).contains("data-field=\"currency-error\"");
        page(web, "/app/payments/reports?provider=BOGUS&view=nonsense&sort=x;drop&dir=sideways&page=-4&size=9999");
        page(web, "/app/payments/reports?view=schools&sort=x;drop&dir=sideways&page=99999");
        page(web, "/app/payments/reconciliation?type=BOGUS&stuck=-5&sort=evil&page=-1&size=7&from=nope");
        assertThat(page(web, "/app/payments/reconciliation?school=NOPE" + shortId())).contains("data-field=\"school-error\"");
        String csv = csv(web, "/app/payments/reports/export/refunds?school=NOPE" + shortId(), "payment-refunds.csv");
        assertThat(csv.lines().count()).as("header only").isEqualTo(1);
        assertThat(mvc.perform(get("/app/payments/reports/export/everything").session(web)).andReturn().getResponse().getStatus())
                .isEqualTo(404);
    }

    // ================================================================== reconciliation

    @Test
    @DisplayName("Reconciliation: every category A1–A12 and B1/B2 detected once per payment, severities, thresholds, filters, sorting, paging")
    void reconciliationCategories() throws Exception {
        School r = school("REC");
        School other = school("REC-OTHER");
        UUID rid = r.id();
        Instant now = Instant.now();
        Instant recent = now.minus(Duration.ofHours(1));

        // A1 (two deliveries -> one row), B1, A2, B2: ignored gateway successes in the audit trail
        String a1 = pay(rid, null, null, "RAZORPAY", "CANCELLED", "100.00", "INR", recent, recent, "order_" + shortId());
        ignoredAudit(a1, "CANCELLED", "IGNORED_TRANSITION", "pay_SECRET_A1_1");
        ignoredAudit(a1, "CANCELLED", "IGNORED_TRANSITION", "pay_SECRET_A1_2");
        String b1 = pay(rid, null, null, "RAZORPAY", "FAILED", "100.00", "INR", recent, recent, "order_" + shortId());
        ignoredAudit(b1, "FAILED", "IGNORED_TRANSITION", "pay_SECRET_B1");
        String a2 = pay(rid, null, null, "RAZORPAY", "INITIATED", "100.00", "INR", recent, null, "order_" + shortId());
        ignoredAudit(a2, "INITIATED", "SUBSCRIPTION_ALREADY_PAID", "pay_SECRET_A2");
        String b2 = pay(rid, null, null, "CASHFREE", "INITIATED", "100.00", "INR", recent, null, "cf_" + shortId());
        ignoredAudit(b2, "INITIATED", "AMOUNT_MISMATCH", "pay_SECRET_B2");
        // A3: old open payments (default threshold 24 h for both kinds)
        String a3gw25 = pay(rid, null, null, "RAZORPAY", "INITIATED", "10.00", "INR", now.minus(Duration.ofHours(25)), null, "order_" + shortId());
        String a3gw23 = pay(rid, null, null, "RAZORPAY", "INITIATED", "10.00", "INR", now.minus(Duration.ofHours(23)), null, "order_" + shortId());
        String a3pend = pay(rid, null, null, "CASHFREE", "PENDING", "10.00", "INR", now.minus(Duration.ofHours(30)), null, "cf_" + shortId());
        String a3man = pay(rid, null, null, "MANUAL", "INITIATED", "10.00", "INR", now.minus(Duration.ofHours(25)), null, null);
        String a3gw50 = pay(rid, null, null, "RAZORPAY", "INITIATED", "10.00", "INR", now.minus(Duration.ofHours(50)), null, "order_" + shortId());
        // A4
        Onb pending = onboarding(rid, "PAYMENT_PENDING");
        String a4 = pay(rid, null, pending.id(), "MANUAL", "SUCCESS", "100.00", "INR", recent, recent, null);
        // A5: past payment with neither payment nor waiver; the waived one is not reported
        Onb approved = onboarding(rid, "APPROVED");
        Onb waived = onboarding(rid, "APPROVED");
        write("INSERT INTO onboarding_activity (onboarding_id, action, previous_status, new_status) VALUES (?, 'PAYMENT_WAIVED', 'PAYMENT_PENDING', 'PAYMENT_WAIVED')",
                waived.id());
        // A6: paid 900 for a 1000 subscription
        UUID sub6 = subscription(rid, "CANCELLED");
        String a6 = pay(rid, sub6, null, "MANUAL", "SUCCESS", "900.00", "INR", recent, recent, null);
        // A7: the payment's school differs from its subscription's school
        UUID otherSub = subscription(other.id(), "CANCELLED");
        String a7 = pay(rid, otherSub, null, "MANUAL", "INITIATED", "1000.00", "INR", recent, null, null);
        // A8: two successful payments for one subscription
        UUID sub8 = subscription(rid, "CANCELLED");
        String a8x = pay(rid, sub8, null, "MANUAL", "SUCCESS", "1000.00", "INR", recent, recent, null);
        String a8y = pay(rid, sub8, null, "MANUAL", "SUCCESS", "1000.00", "INR", recent, recent.plusSeconds(5), null);
        // A9: gateway success without provider payment id; gateway payment without order id
        String a9pay = pay(rid, null, null, "RAZORPAY", "SUCCESS", "100.00", "INR", recent, recent, "order_" + shortId());
        clearProviderPaymentId(a9pay);
        String a9ord = pay(rid, null, null, "RAZORPAY", "FAILED", "100.00", "INR", recent, recent, null);
        // A10: one provider order id on two payments
        String dup = "order_dup_" + shortId();
        String a10x = pay(rid, null, null, "RAZORPAY", "FAILED", "100.00", "INR", recent, recent, dup);
        String a10y = pay(rid, null, null, "RAZORPAY", "CANCELLED", "100.00", "INR", recent, recent, dup);
        // A11 + A12 (manual refund with no offline reference, subscription still active)
        School active = school("REC-ACTIVE");
        UUID activeSub = subscription(active.id(), "ACTIVE");
        String a11 = pay(active.id(), activeSub, null, "MANUAL", "REFUNDED", "1000.00", "INR", recent, recent, null);
        refundAudit(a11, recent.plusSeconds(30), "MAN-REFUND-A11", null);
        // A12: simulated gateway refund; a manual refund with an offline reference is not reported
        String a12sim = pay(rid, null, null, "RAZORPAY", "REFUNDED", "100.00", "INR", recent, recent, "order_" + shortId());
        refundAudit(a12sim, recent.plusSeconds(30), "rfnd_rzp_x", null);
        String a12ok = pay(rid, null, null, "MANUAL", "REFUNDED", "100.00", "INR", recent, recent, null);
        refundAudit(a12ok, recent.plusSeconds(30), "MAN-REFUND-OK", "BANK-REF-SECRET");

        Counts counts = as(admin, () -> reconciliation.counts(criteria(null, rid, 24)));
        assertThat(counts.byType()).containsExactlyInAnyOrderEntriesOf(Map.ofEntries(
                Map.entry(ExceptionType.LATE_SUCCESS_AFTER_CANCEL, 1L), Map.entry(ExceptionType.LATE_SUCCESS_AFTER_FAILURE, 1L),
                Map.entry(ExceptionType.SUCCESS_FOR_PAID_SUBSCRIPTION, 1L), Map.entry(ExceptionType.REFUSED_SUCCESS_AMOUNT_MISMATCH, 1L),
                Map.entry(ExceptionType.STUCK_OPEN_PAYMENT, 4L), Map.entry(ExceptionType.SUCCESS_ONBOARDING_NOT_ADVANCED, 1L),
                Map.entry(ExceptionType.ONBOARDING_PAID_WITHOUT_PAYMENT, 1L), Map.entry(ExceptionType.AMOUNT_DIFFERS_FROM_SUBSCRIPTION, 1L),
                Map.entry(ExceptionType.SCHOOL_LINK_MISMATCH, 1L), Map.entry(ExceptionType.MULTIPLE_SUCCESS_FOR_SUBSCRIPTION, 2L),
                Map.entry(ExceptionType.MISSING_PROVIDER_REFERENCE, 2L), Map.entry(ExceptionType.DUPLICATE_PROVIDER_ORDER, 2L),
                Map.entry(ExceptionType.REFUND_NOT_VERIFIED, 1L)));
        assertThat(counts.bySeverity(Severity.CRITICAL)).isEqualTo(3);

        List<ExceptionRow> all = all(criteria(null, rid, 24), Sort.SEVERITY);
        assertThat(all).hasSize((int) counts.total());
        Set<String> keys = new HashSet<>();
        for (ExceptionRow e : all) {
            assertThat(keys.add(e.type() + "/" + (e.paymentId() != null ? e.paymentId() : e.onboardingCode())))
                    .as("no duplicate " + e.type() + " row").isTrue();
            assertThat(e.description()).doesNotContain("pay_SECRET").doesNotContain("order_").doesNotContain("BANK-REF");
        }
        assertThat(all).extracting(e -> e.severity().rank()).isSorted();
        assertThat(codes(all, ExceptionType.LATE_SUCCESS_AFTER_CANCEL)).containsExactly(a1);
        assertThat(descr(all, ExceptionType.LATE_SUCCESS_AFTER_CANCEL)).contains("2 events");
        assertThat(codes(all, ExceptionType.LATE_SUCCESS_AFTER_FAILURE)).containsExactly(b1);
        assertThat(codes(all, ExceptionType.SUCCESS_FOR_PAID_SUBSCRIPTION)).containsExactly(a2);
        assertThat(codes(all, ExceptionType.REFUSED_SUCCESS_AMOUNT_MISMATCH)).containsExactly(b2);
        assertThat(codes(all, ExceptionType.STUCK_OPEN_PAYMENT)).containsExactlyInAnyOrder(a3gw25, a3pend, a3man, a3gw50)
                .doesNotContain(a3gw23);
        assertThat(all.stream().filter(e -> a3pend.equals(e.transactionCode())).findFirst().orElseThrow().description())
                .startsWith("Needs gateway check");
        assertThat(codes(all, ExceptionType.SUCCESS_ONBOARDING_NOT_ADVANCED)).containsExactly(a4);
        assertThat(all.stream().filter(e -> e.type() == ExceptionType.ONBOARDING_PAID_WITHOUT_PAYMENT).map(ExceptionRow::onboardingCode))
                .containsExactly(approved.code());
        assertThat(codes(all, ExceptionType.AMOUNT_DIFFERS_FROM_SUBSCRIPTION)).containsExactly(a6);
        assertThat(codes(all, ExceptionType.SCHOOL_LINK_MISMATCH)).containsExactly(a7);
        assertThat(codes(all, ExceptionType.MULTIPLE_SUCCESS_FOR_SUBSCRIPTION)).containsExactlyInAnyOrder(a8x, a8y);
        assertThat(codes(all, ExceptionType.MISSING_PROVIDER_REFERENCE)).containsExactlyInAnyOrder(a9pay, a9ord);
        assertThat(codes(all, ExceptionType.DUPLICATE_PROVIDER_ORDER)).containsExactlyInAnyOrder(a10x, a10y);
        assertThat(codes(all, ExceptionType.REFUND_NOT_VERIFIED)).containsExactly(a12sim).doesNotContain(a12ok);
        assertThat(descr(all, ExceptionType.REFUND_NOT_VERIFIED)).contains("simulated").contains("no money was returned");
        // the critical rows come first
        assertThat(all.subList(0, 3)).extracting(ExceptionRow::severity).containsOnly(Severity.CRITICAL);

        // A11 + A12 for the active school: review only
        List<ExceptionRow> activeRows = all(criteria(null, active.id(), 24), Sort.SEVERITY);
        assertThat(activeRows).extracting(ExceptionRow::type)
                .containsExactlyInAnyOrder(ExceptionType.REFUNDED_SERVICE_ACTIVE, ExceptionType.REFUND_NOT_VERIFIED);
        assertThat(activeRows).extracting(ExceptionRow::severity).containsOnly(Severity.REVIEW);
        assertThat(descr(activeRows, ExceptionType.REFUND_NOT_VERIFIED)).contains("not treated as failed");
        assertThat(descr(activeRows, ExceptionType.REFUNDED_SERVICE_ACTIVE)).contains("still active").contains("not a confirmed error");

        // thresholds: 48 h leaves only the 50-hour-old payment
        assertThat(codes(all(criteria(ExceptionType.STUCK_OPEN_PAYMENT, rid, 48), Sort.SEVERITY), ExceptionType.STUCK_OPEN_PAYMENT))
                .containsExactly(a3gw50);
        // filters: type, provider, date range
        assertThat(all(criteria(ExceptionType.MULTIPLE_SUCCESS_FOR_SUBSCRIPTION, rid, 24), Sort.SEVERITY)).hasSize(2);
        List<ExceptionRow> manual = all(new Criteria(null, rid, PaymentProvider.MANUAL, null, null, 24), Sort.SEVERITY);
        assertThat(manual).allMatch(e -> e.provider() == PaymentProvider.MANUAL);
        assertThat(manual).noneMatch(e -> e.type() == ExceptionType.ONBOARDING_PAID_WITHOUT_PAYMENT);
        assertThat(all(new Criteria(null, rid, null, LocalDate.of(2001, 1, 1), LocalDate.of(2001, 1, 2), 24), Sort.SEVERITY)).isEmpty();
        // sorting and paging: pages concatenate to the full list, without repeats
        List<ExceptionRow> paged = new ArrayList<>();
        for (int p = 0; ; p++) {
            int page = p;
            Page<ExceptionRow> part = as(admin, () -> reconciliation.exceptions(criteria(null, rid, 24), Sort.SEVERITY, PageRequest.of(page, 5)));
            paged.addAll(part.getContent());
            if (!part.hasNext()) {
                break;
            }
        }
        assertThat(paged).extracting(ExceptionRow::transactionCode).containsExactlyElementsOf(
                all.stream().map(ExceptionRow::transactionCode).toList());
        List<ExceptionRow> oldest = all(criteria(null, rid, 24), Sort.OLDEST);
        assertThat(oldest.get(0).transactionCode()).isEqualTo(a3gw50);
        List<ExceptionRow> newest = all(criteria(null, rid, 24), Sort.NEWEST);
        assertThat(newest.get(newest.size() - 1).transactionCode()).isEqualTo(a3gw50);

        // the page: links, threshold header, no provider references or offline reference values
        MockHttpSession web = webLogin(admin);
        String html = page(web, "/app/payments/reconciliation?school=" + r.code() + "&size=50");
        assertThat(rowsWithPayment(html)).contains(a1, b1, a2, b2, a6, a7, a8x, a8y, a12sim);
        assertThat(html).contains("Needs gateway check").contains("<span>24</span> hours")
                .contains("href=\"/app/payments/" + paymentId(a7) + "\"")
                .contains("href=\"/app/onboarding/" + approved.code() + "\"")
                .contains("href=\"/app/payments/reports/subscriptions/" + sub8 + "\"")
                .contains("Critical").contains("Warning").contains("Review")
                .doesNotContain("pay_SECRET").doesNotContain(dup).doesNotContain("BANK-REF-SECRET")
                .doesNotContain("/confirm\"").doesNotContain("/cancel\"").doesNotContain("/refund\"");
        String filtered = page(web, "/app/payments/reconciliation?school=" + r.code() + "&type=MULTIPLE_SUCCESS_FOR_SUBSCRIPTION");
        assertThat(rowsWithPayment(filtered)).containsExactlyInAnyOrder(a8x, a8y);
        assertThat(page(web, "/app/payments/reconciliation?school=" + r.code() + "&stuck=48")).contains("<span>48</span> hours");
        // nothing was changed by reading
        assertThat(jdbc.queryForObject("SELECT status FROM payment_transaction WHERE transaction_code = ?", String.class, a3gw50))
                .isEqualTo("INITIATED");
    }

    // ================================================================== B1 / B2 / B5 end to end

    @Test
    @DisplayName("B1/B2/B5 webhooks: recorded once as ignored events, statuses unchanged, shown in reconciliation")
    void webhookAuditCorrections() throws Exception {
        School s = school("WH");
        String failedOrder = "order_whf_" + shortId();
        String failed = pay(s.id(), null, null, "RAZORPAY", "FAILED", "1180.00", "INR", Instant.now().minusSeconds(60),
                Instant.now().minusSeconds(30), failedOrder);
        String openOrder = "order_who_" + shortId();
        String open = pay(s.id(), null, null, "RAZORPAY", "INITIATED", "1180.00", "INR", Instant.now().minusSeconds(60), null, openOrder);

        // B1: success after FAILED
        String captured = razorpay("payment.captured", failedOrder, "pay_whf_" + shortId(), 118000);
        assertThat(webhookOutcome(captured)).isEqualTo("IGNORED_TRANSITION");
        assertThat(webhookOutcome(captured)).isEqualTo("IGNORED_TRANSITION");
        assertThat(status(failed)).isEqualTo("FAILED");
        assertThat(ignored(failed, "IGNORED_TRANSITION")).isEqualTo(1);
        // B2: success with a wrong amount
        String wrong = razorpay("payment.captured", openOrder, "pay_who_" + shortId(), 100);
        assertThat(webhookOutcome(wrong)).isEqualTo("AMOUNT_MISMATCH");
        assertThat(webhookOutcome(wrong)).isEqualTo("AMOUNT_MISMATCH");
        assertThat(status(open)).isEqualTo("INITIATED");
        assertThat(ignored(open, "AMOUNT_MISMATCH")).isEqualTo(1);
        // B5: unknown event: no status change (previously read as PENDING)
        String unknown = razorpay("order.paid", openOrder, "pay_who2_" + shortId(), 118000);
        assertThat(webhookOutcome(unknown)).isEqualTo("UNSUPPORTED_EVENT");
        assertThat(webhookOutcome(unknown)).isEqualTo("UNSUPPORTED_EVENT");
        assertThat(status(open)).isEqualTo("INITIATED");
        assertThat(ignored(open, "UNSUPPORTED_EVENT")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT new_value->>'providerEvent' FROM audit_log WHERE entity_id = ? "
                + "AND new_value->>'outcome' = 'UNSUPPORTED_EVENT'", String.class, paymentId(open))).isEqualTo("order.paid");
        // B5 for a payment nobody can identify: nothing recorded, nothing invented
        long auditBefore = jdbc.queryForObject("SELECT count(*) FROM audit_log", Long.class);
        assertThat(webhookOutcome(razorpay("order.paid", "order_nobody_" + shortId(), "pay_nobody", 118000))).isEqualTo("NOT_FOUND");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log", Long.class)).isEqualTo(auditBefore);
        // the payments' own rows never moved
        assertThat(jdbc.queryForObject("SELECT version FROM payment_transaction WHERE transaction_code = ?", Long.class, open)).isZero();

        List<ExceptionRow> rows = all(criteria(null, s.id(), 24), Sort.SEVERITY);
        assertThat(codes(rows, ExceptionType.LATE_SUCCESS_AFTER_FAILURE)).containsExactly(failed);
        assertThat(codes(rows, ExceptionType.REFUSED_SUCCESS_AMOUNT_MISMATCH)).containsExactly(open);
        // the payment page labels the unsupported event and still shows no provider payload
        String detail = page(webLogin(admin), "/app/payments/" + paymentId(open));
        assertThat(detail).contains("Unsupported gateway event not applied").contains("Gateway success not applied")
                .doesNotContain("order.paid").doesNotContain(RZP_WEBHOOK_SECRET);
    }

    // ================================================================== performance

    @Test
    @DisplayName("Query count is fixed whatever the number of rows (no N+1): reports and reconciliation")
    void fixedStatementCount() throws Exception {
        String few = "nf" + shortId();
        String many = "nm" + shortId();
        Instant base = t("2032-02-10T04:00:00Z");
        List<School> fewSchools = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            School s = school(few);
            fewSchools.add(s);
            seedSchool(s, base);
        }
        List<School> manySchools = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            School s = school(many);
            manySchools.add(s);
            seedSchool(s, base.plus(Duration.ofDays(31)));
        }
        MockHttpSession web = webLogin(admin);
        Statistics stats = masterEmf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            List<String> paths = List.of("/app/payments/reports?view=%s&from=%s&to=%s&size=50",
                    "/app/payments/reports/export/%s?from=%s&to=%s");
            for (String view : List.of("summary", "providers", "schools", "refunds")) {
                for (String pattern : paths) {
                    String feb = pattern.formatted(view, "2032-02-01", "2032-02-29");
                    String mar = pattern.formatted(view, "2032-03-01", "2032-03-31");
                    statements(stats, web, feb);
                    long two = statements(stats, web, feb);
                    long twenty = statements(stats, web, mar);
                    System.out.println("[payment reports] " + feb.replace("2032-02-01", "*") + ": " + two + " vs " + twenty);
                    assertThat(twenty).as(mar).isEqualTo(two);
                }
            }
            long recTwo = statements(stats, web, "/app/payments/reconciliation?from=2032-02-01&to=2032-02-29&size=50");
            long recTwenty = statements(stats, web, "/app/payments/reconciliation?from=2032-03-01&to=2032-03-31&size=50");
            System.out.println("[payment reconciliation] statements: " + recTwo + " vs " + recTwenty);
            assertThat(recTwenty).isEqualTo(recTwo);
        } finally {
            stats.setStatisticsEnabled(false);
        }
        assertThat(fewSchools).hasSize(2);
        assertThat(manySchools).hasSize(20);
    }

    private void seedSchool(School s, Instant at) {
        pay(s.id(), null, null, "MANUAL", "SUCCESS", "10.00", "INR", at, at.plusSeconds(60), null);
        String refunded = pay(s.id(), null, null, "MANUAL", "REFUNDED", "20.00", "INR", at, at.plusSeconds(60), null);
        refundAudit(refunded, at.plusSeconds(120), "MAN-REFUND-" + shortId(), null);
        pay(s.id(), null, null, "RAZORPAY", "INITIATED", "5.00", "INR", at, null, "order_" + shortId());
    }

    private long statements(Statistics stats, MockHttpSession web, String path) throws Exception {
        stats.clear();
        MvcResult r = mvc.perform(get(java.net.URI.create(path)).session(web)).andReturn();
        assertThat(r.getResponse().getStatus()).as(path).isEqualTo(200);
        return stats.getPrepareStatementCount();
    }

    // ================================================================== helpers

    private Criteria criteria(ExceptionType type, UUID schoolId, int stuck) {
        return new Criteria(type, schoolId, null, null, null, stuck);
    }

    private List<ExceptionRow> all(Criteria criteria, Sort sort) {
        return as(admin, () -> reconciliation.exceptions(criteria, sort, PageRequest.of(0, 1000))).getContent();
    }

    private static List<String> codes(List<ExceptionRow> rows, ExceptionType type) {
        return rows.stream().filter(e -> e.type() == type).map(ExceptionRow::transactionCode).toList();
    }

    private static String descr(List<ExceptionRow> rows, ExceptionType type) {
        return rows.stream().filter(e -> e.type() == type).findFirst().orElseThrow().description();
    }

    private static void assertMoney(com.vidya.master.payment.reporting.PaymentReportViews.Money m, long count, String amount) {
        assertThat(m.count()).isEqualTo(count);
        assertThat(m.amount()).isEqualByComparingTo(amount);
    }

    private static Instant t(String iso) {
        return Instant.parse(iso);
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }

    private record School(UUID id, String code, String name) {
    }

    private record Onb(UUID id, String code) {
    }

    private School school(String tag) {
        UUID id = UUID.randomUUID();
        String code = "PRS" + id.toString().substring(0, 8).toUpperCase();
        String name = "Payment School " + tag + " " + code;
        write("INSERT INTO school (id, school_code, school_name, email, status) VALUES (?, ?, ?, ?, 'ACTIVE')",
                id, code, name, code.toLowerCase() + "@school.test");
        return new School(id, code, name);
    }

    private UUID subscription(UUID schoolId, String status) {
        UUID id = UUID.randomUUID();
        write("INSERT INTO school_subscription (id, subscription_code, school_id, plan_id, plan_code, plan_version, start_date, "
                        + "end_date, billing_cycle, base_amount, discount_amount, tax_amount, final_amount, currency, status, auto_renew) "
                        + "SELECT ?, ?, ?, id, plan_code, version, CURRENT_DATE - 20, CURRENT_DATE + 10, billing_cycle, base_price, 0, 0, "
                        + "base_price, currency, ?, false FROM subscription_plan WHERE id = ?",
                id, "SUB-PR-" + shortId().toUpperCase(), schoolId, status, planId);
        return id;
    }

    private Onb onboarding(UUID schoolId, String status) {
        UUID id = UUID.randomUUID();
        String code = "ONB-PR" + shortId().toUpperCase();
        write("INSERT INTO school_onboarding (id, onboarding_code, school_id, status) VALUES (?, ?, ?, ?)", id, code, schoolId, status);
        return new Onb(id, code);
    }

    private String pay(UUID schoolId, UUID subscriptionId, UUID onboardingId, String provider, String status, String amount,
                       String currency, Instant initiatedAt, Instant completedAt, String providerOrderId) {
        String code = "TXN-PR" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
        // settled payments carry a provider reference (bank UTR for manual, gateway payment id otherwise)
        String providerTxn = "SUCCESS".equals(status) || "REFUNDED".equals(status)
                ? ("MANUAL".equals(provider) ? "UTR-" : "pay_") + shortId() : null;
        Instant updated = completedAt != null ? completedAt : initiatedAt;
        write("INSERT INTO payment_transaction (transaction_code, school_id, subscription_id, onboarding_id, amount, currency, status, "
                        + "payment_provider, provider_transaction_id, provider_order_id, idempotency_key, initiated_at, completed_at, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                code, schoolId, subscriptionId, onboardingId, new BigDecimal(amount), currency, status, provider, providerTxn,
                providerOrderId, "IDEM-PR-" + UUID.randomUUID(), Timestamp.from(initiatedAt),
                completedAt == null ? null : Timestamp.from(completedAt), Timestamp.from(initiatedAt), Timestamp.from(updated));
        return code;
    }

    private void clearProviderPaymentId(String code) {
        write("UPDATE payment_transaction SET provider_transaction_id = NULL WHERE transaction_code = ?", code);
    }

    private void updatedAt(String code, Instant at) {
        write("UPDATE payment_transaction SET updated_at = ? WHERE transaction_code = ?", Timestamp.from(at), code);
    }

    private void refundAudit(String code, Instant at, String refundId, String offlineReference) {
        String json = "{\"transactionCode\":\"" + code + "\",\"status\":\"REFUNDED\",\"source\":\"REFUND\",\"refundId\":\"" + refundId + "\""
                + (offlineReference == null ? "" : ",\"offlineReference\":\"" + offlineReference + "\"") + "}";
        write("INSERT INTO audit_log (entity_type, entity_id, action, old_value, new_value, performed_by_type, created_at) "
                        + "VALUES ('PAYMENT_TRANSACTION', ?, 'STATUS_CHANGE', CAST('{\"status\":\"SUCCESS\"}' AS jsonb), CAST(? AS jsonb), 'SYSTEM', ?)",
                paymentId(code), json, Timestamp.from(at));
    }

    private void ignoredAudit(String code, String previousStatus, String outcome, String providerReference) {
        String json = "{\"transactionCode\":\"" + code + "\",\"source\":\"IGNORED_GATEWAY_EVENT\",\"event\":\"SUCCESS\",\"outcome\":\""
                + outcome + "\",\"providerReference\":\"" + providerReference + "\",\"provider\":\"RAZORPAY\"}";
        write("INSERT INTO audit_log (entity_type, entity_id, action, old_value, new_value, performed_by_type) "
                        + "VALUES ('PAYMENT_TRANSACTION', ?, 'UPDATE', CAST(? AS jsonb), CAST(? AS jsonb), 'SYSTEM')",
                paymentId(code), "{\"status\":\"" + previousStatus + "\"}", json);
    }

    private UUID paymentId(String code) {
        return jdbc.queryForObject("SELECT id FROM payment_transaction WHERE transaction_code = ?", UUID.class, code);
    }

    private String status(String code) {
        return jdbc.queryForObject("SELECT status FROM payment_transaction WHERE transaction_code = ?", String.class, code);
    }

    private int ignored(String code, String outcome) {
        return jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE entity_id = ? AND new_value->>'source' = 'IGNORED_GATEWAY_EVENT' "
                + "AND new_value->>'outcome' = ?", Integer.class, paymentId(code), outcome);
    }

    private static String razorpay(String event, String order, String paymentId, long paise) {
        return "{\"event\":\"" + event + "\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"" + paymentId
                + "\",\"order_id\":\"" + order + "\",\"amount\":" + paise + ",\"currency\":\"INR\",\"method\":\"upi\"}}}}";
    }

    private String webhookOutcome(String body) throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/webhooks/payments/razorpay").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-Razorpay-Signature", hmacHex(body))).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        return JsonPath.read(r.getResponse().getContentAsString(), "$.data.outcome");
    }

    private static String hmacHex(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(RZP_WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private PlatformUser user(PlatformRole role, UUID schoolId) {
        String id = shortId();
        UUID school = role.getScope().isSchoolBound() && schoolId == null ? school("USR").id() : schoolId;
        PlatformUser user = new PlatformUser("USR-PR-" + id.toUpperCase(), role.name().toLowerCase() + "-" + id + "@reports.test",
                passwordHash, "Test", role.name() + id, "+919800000000", role, school);
        return userRepository.save(user);
    }

    private void override(PlatformUser user, String permissionCode, String effect) {
        write("INSERT INTO user_permission_override (user_id, permission_id, effect, reason) "
                + "SELECT ?, id, ?, 'Step 3.9 Phase 3 test' FROM access_permission WHERE permission_code = ?", user.getId(), effect, permissionCode);
        effectiveAccessService.evict(user.getId());
    }

    private MockHttpSession webLogin(PlatformUser user) throws Exception {
        MvcResult r = mvc.perform(post("/login").with(csrf()).param("email", user.getEmail()).param("password", PASSWORD)).andReturn();
        assertThat(r.getResponse().getRedirectedUrl()).as("login of " + user.getEmail()).isEqualTo("/app");
        return (MockHttpSession) r.getRequest().getSession(false);
    }

    private String page(MockHttpSession web, String path) throws Exception {
        MvcResult r = mvc.perform(get(java.net.URI.create(path)).session(web)).andReturn();
        assertThat(r.getResponse().getStatus()).as(path).isEqualTo(200);
        return r.getResponse().getContentAsString();
    }

    private String csv(MockHttpSession web, String path, String fileName) throws Exception {
        MvcResult r = mvc.perform(get(java.net.URI.create(path)).session(web)).andReturn();
        assertThat(r.getResponse().getStatus()).as(path).isEqualTo(200);
        assertThat(r.getResponse().getContentType()).isEqualTo("text/csv;charset=UTF-8");
        assertThat(r.getResponse().getHeader("Content-Disposition")).isEqualTo("attachment; filename=\"" + fileName + "\"");
        return new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    private static List<String> rows(String html) {
        Matcher m = PAYMENT_ROW.matcher(html);
        List<String> codes = new ArrayList<>();
        while (m.find()) {
            codes.add(m.group(1));
        }
        return codes;
    }

    private static List<String> rowsWithPayment(String html) {
        return rows(html).stream().filter(c -> !c.isBlank()).toList();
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
