package com.vidya.integration.payments;

import com.jayway.jsonpath.JsonPath;
import com.vidya.master.onboarding.management.OnboardingManagementService;
import com.vidya.master.payment.dto.ManualPaymentConfirmRequest;
import com.vidya.master.payment.dto.PaymentRefundRequest;
import com.vidya.master.payment.dto.VerifyPaymentRequest;
import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.payment.gateway.PaymentGatewayProvider;
import com.vidya.master.payment.gateway.PaymentGatewayRegistry;
import com.vidya.master.payment.gateway.model.CreateOrderResult;
import com.vidya.master.payment.gateway.model.GatewayRefundRequest;
import com.vidya.master.payment.gateway.model.PaymentOrderRequest;
import com.vidya.master.payment.gateway.model.PaymentRefundResult;
import com.vidya.master.payment.gateway.model.PaymentVerificationRequest;
import com.vidya.master.payment.gateway.model.PaymentVerificationResult;
import com.vidya.master.payment.gateway.model.WebhookProcessingResult;
import com.vidya.master.payment.management.PlatformPaymentOperationsService;
import com.vidya.master.payment.service.PaymentService;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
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

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Step 3.9 Phase 2: the three operations of the platform payment page (confirm received, cancel, refund in full) against
 * PostgreSQL and Redis containers: real sign-in, permissions and overrides from the database, method security on the web
 * handlers and the operations service, the real payment service with its row locks, the onboarding workflow handlers,
 * signed Razorpay webhooks, and the audit trail. Gateway refunds go through a counting wrapper of the (simulated) gateways.
 * Every school, plan, subscription, application, payment and account is created by the test in throw-away containers.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@Testcontainers
class PaymentOperationsPostgresIntegrationTest {

    private static final String PASSWORD = "Password@123";
    private static final String RZP_KEY_SECRET = "rzp_p2_secret";
    private static final String RZP_WEBHOOK_SECRET = "rzp_p2_webhook";
    private static final String AMOUNT = "1000.00";
    private static final long PAISE = 100000;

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
        r.add("vidya.security.jwt.secret", () -> "step-3-9-payment-operations-integration-secret-256-bits!!!");
        r.add("vidya.payment.razorpay.key-secret", () -> RZP_KEY_SECRET);
        r.add("vidya.payment.razorpay.webhook-secret", () -> RZP_WEBHOOK_SECRET);
    }

    /** Counts gateway refund calls; can fail them or slow them down. Everything else goes to the real (simulated) gateway. */
    static final class CountingGateway implements PaymentGatewayProvider {
        static final AtomicInteger REFUNDS = new AtomicInteger();
        static volatile boolean fail;
        static volatile long delayMillis;
        private final PaymentGatewayProvider delegate;

        CountingGateway(PaymentGatewayProvider delegate) {
            this.delegate = delegate;
        }

        @Override public PaymentProvider getProviderType() { return delegate.getProviderType(); }
        @Override public CreateOrderResult createOrder(PaymentOrderRequest r) { return delegate.createOrder(r); }
        @Override public PaymentVerificationResult verifyPayment(PaymentVerificationRequest r) { return delegate.verifyPayment(r); }
        @Override public WebhookProcessingResult processWebhook(String p, Map<String, String> h) { return delegate.processWebhook(p, h); }

        @Override
        public PaymentRefundResult processRefund(GatewayRefundRequest request) {
            REFUNDS.incrementAndGet();
            if (delayMillis > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (fail) {
                return PaymentRefundResult.builder().successful(false).failureReason("simulated gateway failure").build();
            }
            return delegate.processRefund(request);
        }
    }

    @TestConfiguration
    static class TestConfig {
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

        @Bean
        @Primary
        PaymentGatewayRegistry countingGatewayRegistry(List<PaymentGatewayProvider> gateways) {
            return new PaymentGatewayRegistry(gateways.stream().<PaymentGatewayProvider>map(CountingGateway::new).toList());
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
    @Autowired private PlatformPaymentOperationsService operations;
    @Autowired private PaymentService paymentService;
    @Autowired private OnboardingManagementService onboardingManagement;
    @Autowired @Qualifier("masterDataSource") private DataSource masterDataSource;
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
            planId = as(admin, () -> plans.createPlan("PO_" + shortId().toUpperCase(), new PlanTerms("Plan 1000", "Test plan",
                    BillingCycle.MONTHLY, new BigDecimal(AMOUNT), "INR", 0, PlanTier.PRO, LocalDate.now(), List.of())));
            Long v = jdbc.queryForObject("SELECT version_lock FROM subscription_plan WHERE id = ?", Long.class, planId);
            as(admin, () -> plans.publish(planId, v == null ? 0 : v, false));
        }
        CountingGateway.REFUNDS.set(0);
        CountingGateway.fail = false;
        CountingGateway.delayMillis = 0;
    }

    @AfterEach
    void tearDown() {
        CountingGateway.fail = false;
        CountingGateway.delayMillis = 0;
    }

    // ================================================================== authorization

    @Test
    @DisplayName("Authorization: each operation needs its permission on a platform account; overrides never lift other accounts in; "
            + "denials change nothing and write no audit")
    void authorization() throws Exception {
        Fx open = context("AUTH", "PAYMENT_PENDING");
        String openCode = payment(open, "MANUAL", "INITIATED", Instant.now(), null, null);
        UUID openId = paymentId(openCode);
        Fx paid = context("AUTHPAID", "PAYMENT_COMPLETED");
        String paidCode = payment(paid, "MANUAL", "SUCCESS", Instant.now(), "UTR-AUTH-" + shortId(), null);
        UUID paidId = paymentId(paidCode);

        PlatformUser staffNone = user(PlatformRole.PLATFORM_STAFF, null);
        PlatformUser staffRead = user(PlatformRole.PLATFORM_STAFF, null);
        override(staffRead, "PAYMENT_READ");
        PlatformUser owner = user(PlatformRole.SCHOOL_OWNER, open.school());
        PlatformUser community = user(PlatformRole.COMMUNITY_ADMIN, null);
        override(community, "PAYMENT_READ", "PAYMENT_MANUAL_CONFIRM", "PAYMENT_REFUND");
        PlatformUser accounts = user(PlatformRole.ACCOUNTS, paid.school());
        override(accounts, "PAYMENT_MANUAL_CONFIRM", "PAYMENT_REFUND");
        var communityAccess = effectiveAccessService.resolveFresh(community);
        assertThat(communityAccess.hasPermission("PAYMENT_MANUAL_CONFIRM") && communityAccess.hasPermission("PAYMENT_REFUND"))
                .as("the community account really holds both permissions, so only the platform-account rule refuses it").isTrue();
        var accountsAccess = effectiveAccessService.resolveFresh(accounts);
        assertThat(accountsAccess.hasPermission("PAYMENT_REFUND"))
                .as("ACCOUNTS really holds PAYMENT_REFUND, so only the platform-account rule refuses its web refund").isTrue();
        assertThat(accountsAccess.hasPermission("PAYMENT_MANUAL_CONFIRM"))
                .as("a school account loses the platform-scope permission even when granted").isFalse();

        String openBefore = snapshot(open, openId);
        String paidBefore = snapshot(paid, paidId);
        for (PlatformUser denied : List.of(staffNone, staffRead, owner, community, accounts)) {
            MockHttpSession web = webLogin(denied);
            for (String[] op : List.of(
                    new String[]{"/app/payments/" + openId + "/confirm", "INITIATED"},
                    new String[]{"/app/payments/" + openId + "/cancel", "INITIATED"},
                    new String[]{"/app/payments/" + paidId + "/refund", "SUCCESS"})) {
                MvcResult r = mvc.perform(post(op[0]).with(csrf()).session(web).param("expectedStatus", op[1])
                        .param("method", "NEFT").param("reference", "UTR-DENIED").param("reason", "denied")).andReturn();
                assertThat(r.getResponse().getStatus()).as(denied.getPlatformRole() + " POST " + op[0]).isEqualTo(403);
                assertThat(r.getResponse().getContentAsString()).doesNotContain(openCode).doesNotContain(paidCode);
            }
            assertThatThrownBy(() -> as(denied, () -> operations.confirmReceived(openId, PaymentStatus.INITIATED,
                    PaymentMethod.NEFT, "UTR-DENIED", null))).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> as(denied, () -> operations.cancel(openId, PaymentStatus.INITIATED, "denied")))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> as(denied, () -> operations.refundInFull(paidId, PaymentStatus.SUCCESS, "denied", null)))
                    .isInstanceOf(AccessDeniedException.class);
        }
        assertThat(snapshot(open, openId)).as("no denied request changed anything").isEqualTo(openBefore);
        assertThat(snapshot(paid, paidId)).as("no denied request changed anything").isEqualTo(paidBefore);

        // A read-only platform account sees the page but no operation and no dialog
        String readOnly = page(webLogin(staffRead), "/app/payments/" + openId);
        assertThat(readOnly).contains(openCode).doesNotContain("data-section=\"payment-actions\"")
                .doesNotContain("/app/payments/" + openId + "/").doesNotContain("name=\"expectedStatus\"");

        // Without a CSRF token even the administrator is refused (the web chain sends it to /login?expired)
        MvcResult noCsrf = mvc.perform(post("/app/payments/" + openId + "/cancel").session(webLogin(admin))
                .param("expectedStatus", "INITIATED").param("reason", "no csrf")).andReturn();
        assertThat(noCsrf.getResponse().getRedirectedUrl()).isEqualTo("/login?expired");
        assertThat(snapshot(open, openId)).isEqualTo(openBefore);

        // PAYMENT_REFUND on a platform account allows the web refund only (not confirm / cancel)
        PlatformUser staffRefund = user(PlatformRole.PLATFORM_STAFF, null);
        override(staffRefund, "PAYMENT_READ", "PAYMENT_REFUND");
        MockHttpSession refunder = webLogin(staffRefund);
        assertThat(page(refunder, "/app/payments/" + paidId)).contains("data-action=\"refund\"").doesNotContain("data-action=\"cancel\"");
        assertThat(page(refunder, "/app/payments/" + openId)).doesNotContain("data-action=\"confirm\"").doesNotContain("data-action=\"cancel\"");
        // The REST refund keeps its own, unchanged role rule: a staff account with PAYMENT_REFUND is still refused there
        MvcResult rest = mvc.perform(post("/api/v1/payments/refund").header("Authorization", "Bearer " + token(staffRefund))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"transactionCode\":\"" + paidCode + "\",\"amount\":" + AMOUNT + ",\"reason\":\"rest\"}")).andReturn();
        assertThat(rest.getResponse().getStatus()).isEqualTo(403);
        assertThat(status(paidId)).isEqualTo("SUCCESS");
        MvcResult done = postAs(refunder, "/app/payments/" + paidId + "/refund", "expectedStatus", "SUCCESS", "reason", "Duplicate transfer");
        assertThat(flash(done, "flashSuccess")).contains("Refund recorded");
        assertThat(status(paidId)).isEqualTo("REFUNDED");
        assertThat(CountingGateway.REFUNDS.get()).isEqualTo(1);
    }

    // ================================================================== manual confirmation

    @Test
    @DisplayName("Confirm: records the money, advances the application once, audits the actor; repeats, stale pages, bad input "
            + "and reused references change nothing")
    void manualConfirmation() throws Exception {
        Fx fx = context("CONF", "PAYMENT_PENDING");
        String code = payment(fx, "MANUAL", "INITIATED", Instant.now(), null, null);
        UUID id = paymentId(code);
        MockHttpSession web = webLogin(admin);

        String page = page(web, "/app/payments/" + id);
        assertThat(page).contains("data-action=\"confirm\"").contains("data-action=\"cancel\"").doesNotContain("data-action=\"refund\"")
                .contains("name=\"expectedStatus\" value=\"INITIATED\"").contains("name=\"_csrf\"")
                .contains("data-field=\"confirm-onboarding-note\"");

        // input is checked on the server, whatever the browser sends
        String untouched = snapshot(fx, id);
        assertThat(flash(postAs(web, "/app/payments/" + id + "/confirm", "expectedStatus", "INITIATED", "method", "NEFT"), "flashError"))
                .contains("reference");
        assertThat(flash(postAs(web, "/app/payments/" + id + "/confirm", "expectedStatus", "INITIATED", "reference", "UTR-1"), "flashError"))
                .contains("how the money was paid");
        assertThat(flash(postAs(web, "/app/payments/" + id + "/confirm", "expectedStatus", "INITIATED", "method", "NEFT",
                "reference", "R".repeat(101)), "flashError")).contains("100 characters");
        assertThat(flash(postAs(web, "/app/payments/" + id + "/confirm", "method", "NEFT", "reference", "UTR-1"), "flashError"))
                .contains("out of date");
        assertThat(flash(postAs(web, "/app/payments/" + id + "/confirm", "expectedStatus", "PENDING", "method", "NEFT",
                "reference", "UTR-1"), "flashError")).contains("changed after the page was loaded");
        // a bank reference already recorded on another payment is a conflict
        Fx other = context("CONFOTHER", "PAYMENT_COMPLETED");
        String usedRef = "UTR-USED-" + shortId();
        payment(other, "MANUAL", "SUCCESS", Instant.now(), usedRef, null);
        assertThat(flash(postAs(web, "/app/payments/" + id + "/confirm", "expectedStatus", "INITIATED", "method", "NEFT",
                "reference", usedRef), "flashError")).contains("already recorded on another payment");
        assertThat(snapshot(fx, id)).as("refused confirmations change nothing").isEqualTo(untouched);

        String ref = "UTR-OK-" + shortId();
        MvcResult ok = postAs(web, "/app/payments/" + id + "/confirm", "expectedStatus", "INITIATED", "method", "NEFT",
                "reference", ref, "notes", "secret staff note " + ref);
        assertThat(ok.getResponse().getRedirectedUrl()).isEqualTo("/app/payments/" + id);
        assertThat(flash(ok, "flashSuccess")).contains("recorded as received").contains("ready for approval");
        assertThat(status(id)).isEqualTo("SUCCESS");
        assertThat(onboardingStatus(fx)).isEqualTo("PAYMENT_COMPLETED");
        assertThat(activities(fx, "PAYMENT_COMPLETED")).isEqualTo(1);
        assertThat(audits(id, "MANUAL_CONFIRMATION")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT performed_by FROM audit_log WHERE entity_id = ? AND new_value->>'source' = 'MANUAL_CONFIRMATION'",
                UUID.class, id)).isEqualTo(admin.getId());

        // The same form submitted again (double click, back button) changes nothing
        String after = snapshot(fx, id);
        assertThat(flash(postAs(web, "/app/payments/" + id + "/confirm", "expectedStatus", "INITIATED", "method", "NEFT",
                "reference", ref), "flashError")).contains("it is now success");
        // and the existing code-based (REST) confirmation stays idempotent: same payment back, no second event or audit
        var again = as(admin, () -> paymentService.confirmManualPayment(ManualPaymentConfirmRequest.builder()
                .transactionCode(code).paymentMethod(PaymentMethod.NEFT).referenceNumber(ref).build()));
        assertThat(again.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(snapshot(fx, id)).isEqualTo(after);
        assertThat(activities(fx, "PAYMENT_COMPLETED")).isEqualTo(1);

        // the page shows the result and the confirmer, never the staff note
        String done = page(web, "/app/payments/" + id);
        assertThat(done).contains("Manual confirmation").contains(admin.getFullName()).doesNotContain("secret staff note")
                .doesNotContain("data-action=\"confirm\"").contains("data-action=\"refund\"");
    }

    @Test
    @DisplayName("Confirm: the payment page needs the application awaiting payment, so a payment is never recorded without it")
    void confirmNeedsApplicationAwaitingPayment() throws Exception {
        Fx fx = context("CONFAPP", "PLAN_SELECTED");
        String code = payment(fx, "MANUAL", "INITIATED", Instant.now(), null, null);
        UUID id = paymentId(code);
        String before = snapshot(fx, id);
        assertThat(page(webLogin(admin), "/app/payments/" + id)).doesNotContain("data-action=\"confirm\"");
        assertThatThrownBy(() -> as(admin, () -> operations.confirmReceived(id, PaymentStatus.INITIATED, PaymentMethod.NEFT,
                "UTR-APP-" + shortId(), null))).hasMessageContaining("not awaiting payment");
        assertThat(snapshot(fx, id)).isEqualTo(before);
    }

    @Test
    @DisplayName("Concurrency: two confirmations of one payment, queued on the subscription lock, record it once")
    void concurrentConfirmationOfOnePayment() throws Exception {
        Fx fx = context("CC1", "PAYMENT_PENDING");
        UUID id = paymentId(payment(fx, "MANUAL", "INITIATED", Instant.now(), null, null));
        List<Outcome> outcomes = whileLocked("SELECT id FROM school_subscription WHERE id = ? FOR UPDATE", fx.subscription(),
                () -> operations.confirmReceived(id, PaymentStatus.INITIATED, PaymentMethod.NEFT, "UTR-CC1-A-" + shortId(), null),
                () -> operations.confirmReceived(id, PaymentStatus.INITIATED, PaymentMethod.NEFT, "UTR-CC1-B-" + shortId(), null));
        System.out.println("[concurrent confirm, same payment] " + outcomes);
        assertThat(outcomes.stream().filter(Outcome::ok).count()).isEqualTo(1);
        assertThat(status(id)).isEqualTo("SUCCESS");
        assertThat(audits(id, "MANUAL_CONFIRMATION")).isEqualTo(1);
        assertThat(activities(fx, "PAYMENT_COMPLETED")).isEqualTo(1);
    }

    @Test
    @DisplayName("Concurrency: confirmations of two different payments of one subscription leave exactly one SUCCESS")
    void concurrentConfirmationOfTwoPaymentsOfOneSubscription() throws Exception {
        for (int round = 0; round < 3; round++) {
            Fx fx = context("CC2", null);
            UUID a = paymentId(payment(fx, "MANUAL", "INITIATED", Instant.now(), null, null));
            UUID b = paymentId(payment(fx, "MANUAL", "PENDING", Instant.now(), null, null));
            List<Outcome> outcomes = whileLocked("SELECT id FROM school_subscription WHERE id = ? FOR UPDATE", fx.subscription(),
                    () -> operations.confirmReceived(a, PaymentStatus.INITIATED, PaymentMethod.NEFT, "UTR-CC2-A-" + shortId(), null),
                    () -> operations.confirmReceived(b, PaymentStatus.PENDING, PaymentMethod.NEFT, "UTR-CC2-B-" + shortId(), null));
            System.out.println("[concurrent confirm, two payments] round " + round + ": " + outcomes);
            assertThat(outcomes.stream().filter(Outcome::ok).count()).isEqualTo(1);
            assertThat(outcomes.stream().filter(o -> !o.ok()).findFirst().orElseThrow().error())
                    .contains("already been paid by another payment");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_transaction WHERE subscription_id = ? AND status = 'SUCCESS'",
                    Integer.class, fx.subscription())).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("Gateway success (verification and webhook) cannot pay a subscription another payment already paid; "
            + "the ignored webhook is audited once")
    void gatewayCannotBypassPaidSubscription() throws Exception {
        Fx fx = context("BYP", null);
        payment(fx, "MANUAL", "SUCCESS", Instant.now(), "UTR-BYP-" + shortId(), null);
        String order = "order_byp_" + shortId();
        String gatewayCode = payment(fx, "RAZORPAY", "INITIATED", Instant.now(), null, order);
        UUID gatewayId = paymentId(gatewayCode);
        String before = snapshot(fx, gatewayId);

        String pay = "pay_byp_" + shortId();
        assertThatThrownBy(() -> as(admin, () -> paymentService.verifyPayment(VerifyPaymentRequest.builder()
                .transactionCode(gatewayCode).providerOrderId(order).providerPaymentId(pay)
                .providerSignature(hmacHex(order + "|" + pay, RZP_KEY_SECRET)).build())))
                .hasMessageContaining("already been paid by another payment");
        assertThat(snapshot(fx, gatewayId)).isEqualTo(before);

        String event = captured(order, pay, PAISE);
        assertThat(webhookOutcome(event)).isEqualTo("SUBSCRIPTION_ALREADY_PAID");
        assertThat(webhookOutcome(event)).isEqualTo("SUBSCRIPTION_ALREADY_PAID");
        assertThat(status(gatewayId)).isEqualTo("INITIATED");
        assertThat(audits(gatewayId, "IGNORED_GATEWAY_EVENT")).as("one entry for repeated deliveries").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_transaction WHERE subscription_id = ? AND status = 'SUCCESS'",
                Integer.class, fx.subscription())).isEqualTo(1);
    }

    // ================================================================== cancellation

    @Test
    @DisplayName("Cancel: open manual payments at any age; gateway payments only when INITIATED, 24 hours old and without a "
            + "provider payment id; closed payments never; a reason is required")
    void cancellationRules() throws Exception {
        MockHttpSession web = webLogin(admin);
        Instant old = Instant.now().minus(Duration.ofHours(25));
        Fx fx = context("CAN", null);
        UUID manualInitiated = paymentId(payment(fx, "MANUAL", "INITIATED", Instant.now(), null, null));
        UUID manualPending = paymentId(payment(fx, "MANUAL", "PENDING", Instant.now(), null, null));
        UUID gatewayYoung = paymentId(payment(fx, "RAZORPAY", "INITIATED", Instant.now().minus(Duration.ofHours(23)), null, "order_y_" + shortId()));
        UUID gatewayOld = paymentId(payment(fx, "RAZORPAY", "INITIATED", old, null, "order_o_" + shortId()));
        UUID gatewayOldWithId = paymentId(payment(fx, "RAZORPAY", "INITIATED", old, "pay_known_" + shortId(), "order_k_" + shortId()));
        UUID gatewayPending = paymentId(payment(fx, "CASHFREE", "PENDING", old, null, "order_p_" + shortId()));
        Map<String, UUID> closed = new java.util.LinkedHashMap<>();
        for (String st : List.of("SUCCESS", "FAILED", "REFUNDED", "CANCELLED")) {
            closed.put(st, paymentId(payment(context("CAN" + st, null), "MANUAL", st, old, "UTR-" + st + "-" + shortId(), null)));
        }
        String subscriptionBefore = subscriptionRow(fx);

        // reason required and limited
        String untouched = snapshot(fx, manualInitiated);
        assertThat(flash(postAs(web, "/app/payments/" + manualInitiated + "/cancel", "expectedStatus", "INITIATED", "reason", "  "),
                "flashError")).contains("reason");
        assertThat(flash(postAs(web, "/app/payments/" + manualInitiated + "/cancel", "expectedStatus", "INITIATED",
                "reason", "x".repeat(501)), "flashError")).contains("500 characters");
        assertThat(snapshot(fx, manualInitiated)).isEqualTo(untouched);

        // refused: young, known provider payment, pending gateway, closed
        assertThat(page(web, "/app/payments/" + gatewayYoung)).doesNotContain("data-action=\"cancel\"");
        assertThat(cancelError(web, gatewayYoung, "INITIATED")).contains("24 hours");
        assertThat(cancelError(web, gatewayOldWithId, "INITIATED")).contains("already reported a payment id");
        assertThat(cancelError(web, gatewayPending, "PENDING")).contains("pending at the provider");
        for (Map.Entry<String, UUID> c : closed.entrySet()) {
            assertThat(page(web, "/app/payments/" + c.getValue())).doesNotContain("data-action=\"cancel\"");
            assertThat(cancelError(web, c.getValue(), c.getKey())).as(c.getKey()).contains("Only an open");
            assertThat(status(c.getValue())).isEqualTo(c.getKey());
        }
        for (UUID refused : List.of(gatewayYoung, gatewayOldWithId, gatewayPending)) {
            assertThat(status(refused)).isIn("INITIATED", "PENDING");
            assertThat(audits(refused, "PLATFORM_CANCELLATION")).isZero();
        }

        // allowed
        String gatewayPage = page(web, "/app/payments/" + gatewayOld);
        assertThat(gatewayPage).contains("data-action=\"cancel\"").contains("data-field=\"cancel-gateway-note\"").contains("24 hours old");
        for (UUID[] ok : List.of(new UUID[]{manualInitiated}, new UUID[]{manualPending}, new UUID[]{gatewayOld})) {
            String expected = ok[0].equals(manualPending) ? "PENDING" : "INITIATED";
            MvcResult r = postAs(web, "/app/payments/" + ok[0] + "/cancel", "expectedStatus", expected, "reason", "Requested by school");
            assertThat(flash(r, "flashSuccess")).contains("cancelled");
            assertThat(status(ok[0])).isEqualTo("CANCELLED");
            assertThat(jdbc.queryForObject("SELECT performed_by FROM audit_log WHERE entity_id = ? AND new_value->>'source' = 'PLATFORM_CANCELLATION' "
                    + "AND new_value->>'reason' = 'Requested by school'", UUID.class, ok[0])).isEqualTo(admin.getId());
        }
        assertThat(subscriptionRow(fx)).as("cancellation does not change the subscription").isEqualTo(subscriptionBefore);
        assertThat(page(web, "/app/payments/" + manualInitiated)).contains("Platform cancellation").contains("Requested by school");
    }

    @Test
    @DisplayName("Late gateway success after cancellation: nothing changes, it is audited once with the system as actor")
    void lateWebhookAfterCancellation() throws Exception {
        Fx fx = context("LATE", "PAYMENT_PENDING");
        String order = "order_late_" + shortId();
        UUID id = paymentId(payment(fx, "RAZORPAY", "INITIATED", Instant.now().minus(Duration.ofHours(30)), null, order));
        as(admin, () -> operations.cancel(id, PaymentStatus.INITIATED, "Abandoned checkout"));
        assertThat(status(id)).isEqualTo("CANCELLED");
        assertThat(onboardingStatus(fx)).as("its last open payment: application reopened").isEqualTo("PLAN_SELECTED");
        String before = snapshot(fx, id);
        String subscriptionBefore = subscriptionRow(fx);

        String pay = "pay_late_" + shortId();
        String event = captured(order, pay, PAISE);
        assertThat(webhookOutcome(event)).isEqualTo("IGNORED_TRANSITION");
        assertThat(webhookOutcome(event)).isEqualTo("IGNORED_TRANSITION");
        assertThat(status(id)).isEqualTo("CANCELLED");
        assertThat(onboardingStatus(fx)).isEqualTo("PLAN_SELECTED");
        assertThat(subscriptionRow(fx)).isEqualTo(subscriptionBefore);
        assertThat(audits(id, "IGNORED_GATEWAY_EVENT")).isEqualTo(1);
        Map<String, Object> entry = jdbc.queryForMap("SELECT action, performed_by, performed_by_type, new_value::text AS v FROM audit_log "
                + "WHERE entity_id = ? AND new_value->>'source' = 'IGNORED_GATEWAY_EVENT'", id);
        assertThat(entry.get("action")).isEqualTo("UPDATE");
        assertThat(entry.get("performed_by")).isNull();
        assertThat(entry.get("performed_by_type")).isEqualTo("SYSTEM");
        assertThat((String) entry.get("v")).contains(pay).contains("IGNORED_TRANSITION").contains("receivedAt")
                .doesNotContain("payment.captured").doesNotContain("\"status\"");
        // the row of the payment itself is untouched apart from the audit entry
        assertThat(snapshot(fx, id).replaceAll("audit=\\d+", "")).isEqualTo(before.replaceAll("audit=\\d+", ""));

        String page = page(webLogin(admin), "/app/payments/" + id);
        assertThat(page).contains("Gateway success not applied").contains("reconcile it with the gateway")
                .doesNotContain(RZP_WEBHOOK_SECRET).doesNotContain("payment.captured");
    }

    @Test
    @DisplayName("Concurrency: cancel and confirm of one payment end in one consistent state")
    void concurrentCancelAndConfirm() throws Exception {
        for (int round = 0; round < 3; round++) {
            Fx fx = context("CX", "PAYMENT_PENDING");
            UUID id = paymentId(payment(fx, "MANUAL", "INITIATED", Instant.now(), null, null));
            List<Outcome> outcomes = whileLocked("SELECT id FROM school_subscription WHERE id = ? FOR UPDATE", fx.subscription(),
                    () -> operations.cancel(id, PaymentStatus.INITIATED, "Race"),
                    () -> operations.confirmReceived(id, PaymentStatus.INITIATED, PaymentMethod.NEFT, "UTR-CX-" + shortId(), null));
            System.out.println("[concurrent cancel/confirm] round " + round + ": " + outcomes);
            assertThat(outcomes.stream().filter(Outcome::ok).count()).isEqualTo(1);
            String st = status(id);
            String app = onboardingStatus(fx);
            assertThat(st + "/" + app).isIn("SUCCESS/PAYMENT_COMPLETED", "CANCELLED/PLAN_SELECTED");
            assertThat(audits(id, "MANUAL_CONFIRMATION") + audits(id, "PLATFORM_CANCELLATION")).isEqualTo(1);
        }
    }

    // ================================================================== G3 recovery

    @Test
    @DisplayName("G3: cancelling the last open payment reopens payment for the application; a new request is a fresh attempt "
            + "on the same subscription; concurrent requests create one; the onboarding confirmation still works")
    void applicationRecovery() throws Exception {
        Fx fx = context("G3", "PLAN_SELECTED");
        String subCode = jdbc.queryForObject("SELECT subscription_code FROM school_subscription WHERE id = ?", String.class, fx.subscription());
        as(admin, () -> onboardingManagement.requestManualPayment(fx.onboarding(), PaymentMethod.NEFT, null));
        assertThat(onboardingStatus(fx)).isEqualTo("PAYMENT_PENDING");
        UUID manual1 = jdbc.queryForObject("SELECT id FROM payment_transaction WHERE idempotency_key = ?", UUID.class, "ONB-MAN-" + subCode);
        UUID gateway = paymentId(payment(fx, "RAZORPAY", "INITIATED", Instant.now().minus(Duration.ofHours(26)), null, "order_g3_" + shortId()));
        String subscriptionBefore = subscriptionRow(fx);
        MockHttpSession web = webLogin(admin);

        assertThat(page(web, "/app/payments/" + manual1)).contains("data-field=\"cancel-onboarding-note\"");
        assertThat(flash(postAs(web, "/app/payments/" + manual1 + "/cancel", "expectedStatus", "INITIATED", "reason", "Wrong method"),
                "flashSuccess")).contains("cancelled");
        assertThat(onboardingStatus(fx)).as("another payment is still open").isEqualTo("PAYMENT_PENDING");
        assertThat(activities(fx, "PAYMENT_CANCELLED")).isZero();

        assertThat(flash(postAs(web, "/app/payments/" + gateway + "/cancel", "expectedStatus", "INITIATED", "reason", "Abandoned"),
                "flashSuccess")).contains("cancelled");
        assertThat(onboardingStatus(fx)).isEqualTo("PLAN_SELECTED");
        assertThat(activities(fx, "PAYMENT_CANCELLED")).isEqualTo(1);
        assertThat(subscriptionRow(fx)).as("subscription and plan kept").isEqualTo(subscriptionBefore);

        // a new request is a fresh payment, not the cancelled one
        as(admin, () -> onboardingManagement.requestManualPayment(fx.onboarding(), PaymentMethod.UPI, null));
        UUID manual2 = jdbc.queryForObject("SELECT id FROM payment_transaction WHERE idempotency_key = ?", UUID.class, "ONB-MAN-" + subCode + "-R2");
        assertThat(manual2).isNotEqualTo(manual1);
        assertThat(status(manual2)).isEqualTo("INITIATED");
        assertThat(status(manual1)).isEqualTo("CANCELLED");
        assertThat(onboardingStatus(fx)).isEqualTo("PAYMENT_PENDING");
        assertThat(jdbc.queryForObject("SELECT subscription_id FROM payment_transaction WHERE id = ?", UUID.class, manual2))
                .isEqualTo(fx.subscription());

        // cancel it too, then two concurrent requests: one new open payment
        as(admin, () -> operations.cancel(manual2, PaymentStatus.INITIATED, "Again"));
        assertThat(onboardingStatus(fx)).isEqualTo("PLAN_SELECTED");
        List<Outcome> outcomes = concurrently(
                () -> onboardingManagement.requestManualPayment(fx.onboarding(), PaymentMethod.NEFT, null),
                () -> onboardingManagement.requestManualPayment(fx.onboarding(), PaymentMethod.NEFT, null));
        System.out.println("[concurrent payment requests] " + outcomes);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_transaction WHERE onboarding_id = ? AND status IN ('INITIATED','PENDING')",
                Integer.class, fx.onboarding())).isEqualTo(1);
        assertThat(onboardingStatus(fx)).isEqualTo("PAYMENT_PENDING");
        assertThat(subscriptionRow(fx)).isEqualTo(subscriptionBefore);

        // the existing onboarding confirmation settles the fresh payment
        as(admin, () -> onboardingManagement.confirmManualPayment(fx.onboarding(), PaymentMethod.NEFT, "UTR-G3-" + shortId(), null));
        assertThat(onboardingStatus(fx)).isEqualTo("PAYMENT_COMPLETED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_transaction WHERE onboarding_id = ? AND status = 'SUCCESS'",
                Integer.class, fx.onboarding())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_transaction WHERE onboarding_id = ? AND status = 'CANCELLED'",
                Integer.class, fx.onboarding())).as("history kept").isEqualTo(3);
    }

    // ================================================================== refunds

    @Test
    @DisplayName("Refund: full only, SUCCESS only, once; audited with actor, reason and refund id; the offline reference is "
            + "stored but never shown; subscription and application unchanged")
    void refunds() throws Exception {
        MockHttpSession web = webLogin(admin);
        Fx fx = context("REF", "PAYMENT_COMPLETED");
        String code = payment(fx, "MANUAL", "SUCCESS", Instant.now(), "UTR-REF-" + shortId(), null);
        UUID id = paymentId(code);
        String subscriptionBefore = subscriptionRow(fx);

        String page = page(web, "/app/payments/" + id);
        assertThat(page).contains("data-action=\"refund\"").contains("data-field=\"refund-manual-note\"")
                .contains("data-field=\"refund-links-note\"").contains("name=\"reference\"").doesNotContain("data-field=\"refund-simulated-note\"")
                .doesNotContain("name=\"amount\"");

        // gateway failure: nothing changes
        CountingGateway.fail = true;
        String before = snapshot(fx, id);
        assertThat(flash(postAs(web, "/app/payments/" + id + "/refund", "expectedStatus", "SUCCESS", "reason", "Overpaid"), "flashError"))
                .contains("Refund failed");
        assertThat(snapshot(fx, id)).isEqualTo(before);
        CountingGateway.fail = false;
        CountingGateway.REFUNDS.set(0);
        // partial (REST path) and missing reason refused
        assertThatThrownBy(() -> as(admin, () -> paymentService.refundPayment(PaymentRefundRequest.builder().transactionCode(code)
                .amount(new BigDecimal("500.00")).reason("half").build()))).hasMessageContaining("Only full refunds");
        assertThat(flash(postAs(web, "/app/payments/" + id + "/refund", "expectedStatus", "SUCCESS", "reason", ""), "flashError"))
                .contains("reason");
        assertThat(snapshot(fx, id)).isEqualTo(before);
        assertThat(CountingGateway.REFUNDS.get()).isZero();

        String offline = "OFFLINE-RET-" + shortId();
        MvcResult ok = postAs(web, "/app/payments/" + id + "/refund", "expectedStatus", "SUCCESS", "reason", "School closed",
                "reference", offline);
        String message = flash(ok, "flashSuccess");
        assertThat(message).contains("Refund recorded").doesNotContain(offline);
        assertThat(status(id)).isEqualTo("REFUNDED");
        assertThat(CountingGateway.REFUNDS.get()).isEqualTo(1);
        Map<String, Object> audit = jdbc.queryForMap("SELECT performed_by, new_value->>'reason' AS reason, new_value->>'refundId' AS refund, "
                + "new_value->>'offlineReference' AS offline FROM audit_log WHERE entity_id = ? AND new_value->>'source' = 'REFUND'", id);
        assertThat(audit.get("performed_by")).isEqualTo(admin.getId());
        assertThat(audit.get("reason")).isEqualTo("School closed");
        assertThat(audit.get("offline")).isEqualTo(offline);
        String refundId = (String) audit.get("refund");
        assertThat(refundId).startsWith("MAN-REFUND-");
        assertThat(message).contains(refundId);
        assertThat(jdbc.queryForObject("SELECT raw_callback::text FROM payment_transaction WHERE id = ?", String.class, id)).contains(offline);
        assertThat(subscriptionRow(fx)).isEqualTo(subscriptionBefore);
        assertThat(onboardingStatus(fx)).isEqualTo("PAYMENT_COMPLETED");

        String done = page(web, "/app/payments/" + id);
        assertThat(done).contains("data-field=\"refund-id\"").contains(refundId).contains("School closed")
                .doesNotContain(offline).doesNotContain("data-action=\"refund\"");
        assertThat(mvc.perform(get("/app/payments?q=" + code).session(web)).andReturn().getResponse().getContentAsString()).doesNotContain(offline);

        // a second refund (sequential, stale page) is refused and never reaches the gateway
        String refunded = snapshot(fx, id);
        assertThat(flash(postAs(web, "/app/payments/" + id + "/refund", "expectedStatus", "SUCCESS", "reason", "Again"), "flashError"))
                .contains("it is now refunded");
        assertThatThrownBy(() -> as(admin, () -> operations.refundInFull(id, PaymentStatus.REFUNDED, "Again", null)))
                .isInstanceOf(com.vidya.common.exception.InvalidStateTransitionException.class);
        assertThat(snapshot(fx, id)).isEqualTo(refunded);
        assertThat(CountingGateway.REFUNDS.get()).isEqualTo(1);

        // non-SUCCESS payments are refused; an offline reference applies to manual payments only
        Fx openFx = context("REFOPEN", null);
        UUID open = paymentId(payment(openFx, "MANUAL", "INITIATED", Instant.now(), null, null));
        assertThatThrownBy(() -> as(admin, () -> operations.refundInFull(open, PaymentStatus.INITIATED, "No", null)))
                .isInstanceOf(com.vidya.common.exception.InvalidStateTransitionException.class);
        Fx gwFx = context("REFGW", null);
        UUID gw = paymentId(payment(gwFx, "RAZORPAY", "SUCCESS", Instant.now(), "pay_ref_" + shortId(), "order_ref_" + shortId()));
        assertThat(page(web, "/app/payments/" + gw)).contains("data-field=\"refund-simulated-note\"").doesNotContain("name=\"reference\"");
        assertThatThrownBy(() -> as(admin, () -> operations.refundInFull(gw, PaymentStatus.SUCCESS, "Gateway", "OFFLINE-X")))
                .hasMessageContaining("only to manual payments");
        assertThat(status(open)).isEqualTo("INITIATED");
        assertThat(status(gw)).isEqualTo("SUCCESS");
        assertThat(CountingGateway.REFUNDS.get()).isEqualTo(1);
        assertThat(flash(postAs(web, "/app/payments/" + gw + "/refund", "expectedStatus", "SUCCESS", "reason", "Test refund"),
                "flashSuccess")).contains("rfnd_rzp_");
        assertThat(status(gw)).isEqualTo("REFUNDED");
    }

    @Test
    @DisplayName("Concurrency: two refunds of one payment, queued on its row lock, call the gateway once")
    void concurrentRefunds() throws Exception {
        Fx fx = context("CRF", null);
        UUID id = paymentId(payment(fx, "MANUAL", "SUCCESS", Instant.now(), "UTR-CRF-" + shortId(), null));
        CountingGateway.delayMillis = 300;
        List<Outcome> outcomes = whileLocked("SELECT id FROM payment_transaction WHERE id = ? FOR UPDATE", id,
                () -> operations.refundInFull(id, PaymentStatus.SUCCESS, "Race A", null),
                () -> operations.refundInFull(id, PaymentStatus.SUCCESS, "Race B", null));
        System.out.println("[concurrent refunds] gateway calls: " + CountingGateway.REFUNDS.get() + ", " + outcomes);
        assertThat(CountingGateway.REFUNDS.get()).isEqualTo(1);
        assertThat(outcomes.stream().filter(Outcome::ok).count()).isEqualTo(1);
        assertThat(status(id)).isEqualTo("REFUNDED");
        assertThat(audits(id, "REFUND")).isEqualTo(1);
    }

    // ================================================================== fixtures

    /** A school with its current (ACTIVE) subscription and, when {@code onboardingStatus} is given, an application. */
    private record Fx(UUID school, UUID subscription, UUID onboarding) {
    }

    private record Outcome(boolean ok, String error) {
    }

    private Fx context(String tag, String onboardingStatus) {
        UUID school = UUID.randomUUID();
        String code = "POS" + school.toString().substring(0, 8).toUpperCase();
        write("INSERT INTO school (id, school_code, school_name, email, status) VALUES (?, ?, ?, ?, 'ACTIVE')",
                school, code, "Ops School " + tag + " " + code, code.toLowerCase() + "@school.test");
        UUID subscription = UUID.randomUUID();
        write("INSERT INTO school_subscription (id, subscription_code, school_id, plan_id, plan_code, plan_version, start_date, "
                        + "end_date, billing_cycle, base_amount, discount_amount, tax_amount, final_amount, currency, status, auto_renew) "
                        + "SELECT ?, ?, ?, id, plan_code, version, CURRENT_DATE, CURRENT_DATE + 30, billing_cycle, base_price, 0, 0, "
                        + "base_price, currency, 'ACTIVE', false FROM subscription_plan WHERE id = ?",
                subscription, "SUB-PO-" + shortId().toUpperCase(), school, planId);
        UUID onboarding = null;
        if (onboardingStatus != null) {
            onboarding = UUID.randomUUID();
            write("INSERT INTO school_onboarding (id, onboarding_code, school_id, status) VALUES (?, ?, ?, ?)",
                    onboarding, "ONB-PO" + shortId().toUpperCase(), school, onboardingStatus);
        }
        return new Fx(school, subscription, onboarding);
    }

    private String payment(Fx fx, String provider, String status, Instant initiatedAt, String providerTxnId, String providerOrderId) {
        String code = "TXN-PO" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
        String callback = "SUCCESS".equals(status) && "MANUAL".equals(provider)
                ? "{\"confirmedBy\":\"" + admin.getId() + "\",\"notes\":\"fixture note\"}" : null;
        write("INSERT INTO payment_transaction (transaction_code, school_id, subscription_id, onboarding_id, amount, currency, status, "
                        + "payment_provider, provider_transaction_id, provider_order_id, idempotency_key, initiated_at, completed_at, raw_callback) "
                        + "VALUES (?, ?, ?, ?, ?, 'INR', ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))",
                code, fx.school(), fx.subscription(), fx.onboarding(), new BigDecimal(AMOUNT), status, provider, providerTxnId,
                providerOrderId, "IDEM-PO-" + UUID.randomUUID(), java.sql.Timestamp.from(initiatedAt),
                "INITIATED".equals(status) || "PENDING".equals(status) ? null : java.sql.Timestamp.from(initiatedAt.plusSeconds(60)),
                callback);
        return code;
    }

    private UUID paymentId(String code) {
        return jdbc.queryForObject("SELECT id FROM payment_transaction WHERE transaction_code = ?", UUID.class, code);
    }

    private String status(UUID paymentId) {
        return jdbc.queryForObject("SELECT status FROM payment_transaction WHERE id = ?", String.class, paymentId);
    }

    private String onboardingStatus(Fx fx) {
        return jdbc.queryForObject("SELECT status FROM school_onboarding WHERE id = ?", String.class, fx.onboarding());
    }

    private int activities(Fx fx, String action) {
        return jdbc.queryForObject("SELECT count(*) FROM onboarding_activity WHERE onboarding_id = ? AND action = ?",
                Integer.class, fx.onboarding(), action);
    }

    private int audits(UUID paymentId, String source) {
        return jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE entity_type = 'PAYMENT_TRANSACTION' AND entity_id = ? "
                + "AND new_value->>'source' = ?", Integer.class, paymentId, source);
    }

    private String subscriptionRow(Fx fx) {
        return jdbc.queryForObject("SELECT status || '|' || plan_id || '|' || final_amount || '|' || updated_at FROM school_subscription WHERE id = ?",
                String.class, fx.subscription());
    }

    /** Everything an operation could change: the payment row, its audit entries, the subscription and the application. */
    private String snapshot(Fx fx, UUID paymentId) {
        String payment = jdbc.queryForObject("SELECT status || '|' || version || '|' || updated_at || '|' || COALESCE(provider_transaction_id, '') "
                + "|| '|' || COALESCE(raw_callback::text, '') FROM payment_transaction WHERE id = ?", String.class, paymentId);
        int audit = jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE entity_id = ?", Integer.class, paymentId);
        String onboarding = fx.onboarding() == null ? "-" : jdbc.queryForObject("SELECT status || '|' || updated_at || '|' || "
                + "(SELECT count(*) FROM onboarding_activity a WHERE a.onboarding_id = o.id) FROM school_onboarding o WHERE id = ?",
                String.class, fx.onboarding());
        return payment + "|audit=" + audit + "|" + subscriptionRow(fx) + "|" + onboarding;
    }

    private String cancelError(MockHttpSession web, UUID id, String expected) throws Exception {
        return flash(postAs(web, "/app/payments/" + id + "/cancel", "expectedStatus", expected, "reason", "Try"), "flashError");
    }

    // ------------------------------------------------------------------ concurrency helpers

    /**
     * Holds a row lock from a separate connection, starts the two operations (as the administrator), waits until both are
     * blocked on a lock, then releases it, so the two really compete for the row.
     */
    private List<Outcome> whileLocked(String lockSql, UUID row, Supplier<?> first, Supplier<?> second) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try (Connection holder = masterDataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement ps = holder.prepareStatement(lockSql)) {
                ps.setObject(1, row);
                ps.executeQuery().close();
            }
            List<Future<Outcome>> futures = List.of(pool.submit(task(first)), pool.submit(task(second)));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
            int waiting = 0;
            while (System.nanoTime() < deadline && (waiting = waitingOnLocks()) < 2) {
                Thread.sleep(25);
            }
            assertThat(waiting).as("both operations wait for the row lock").isGreaterThanOrEqualTo(2);
            holder.commit();
            List<Outcome> outcomes = new ArrayList<>();
            for (Future<Outcome> f : futures) {
                outcomes.add(f.get(30, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }

    private List<Outcome> concurrently(Supplier<?> first, Supplier<?> second) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
            List<Future<Outcome>> futures = new ArrayList<>();
            for (Supplier<?> s : List.of(first, second)) {
                Callable<Outcome> t = task(s);
                futures.add(pool.submit(() -> {
                    start.await();
                    return t.call();
                }));
            }
            start.countDown();
            List<Outcome> outcomes = new ArrayList<>();
            for (Future<Outcome> f : futures) {
                outcomes.add(f.get(30, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }

    private Callable<Outcome> task(Supplier<?> call) {
        return () -> {
            try {
                as(admin, call::get);
                return new Outcome(true, null);
            } catch (RuntimeException e) {
                return new Outcome(false, e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        };
    }

    private int waitingOnLocks() {
        return jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                + "AND wait_event_type = 'Lock'", Integer.class);
    }

    // ------------------------------------------------------------------ webhooks

    private static String captured(String order, String paymentId, long paise) {
        return "{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"" + paymentId
                + "\",\"order_id\":\"" + order + "\",\"amount\":" + paise + ",\"currency\":\"INR\","
                + "\"method\":\"upi\",\"status\":\"captured\"}}}}";
    }

    private String webhookOutcome(String body) throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/webhooks/payments/razorpay").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-Razorpay-Signature", hmacHex(body, RZP_WEBHOOK_SECRET))).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        return JsonPath.read(r.getResponse().getContentAsString(), "$.data.outcome");
    }

    private static String hmacHex(String data, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ accounts and requests

    private PlatformUser user(PlatformRole role, UUID schoolId) {
        String id = shortId();
        UUID school = role.getScope().isSchoolBound() && schoolId == null ? context("USR", null).school() : schoolId;
        PlatformUser user = new PlatformUser("USR-PO-" + id.toUpperCase(), role.name().toLowerCase() + "-" + id + "@payops.test",
                passwordHash, "Test", role.name() + id, "+919800000000", role, school);
        return userRepository.save(user);
    }

    private void override(PlatformUser user, String... permissionCodes) {
        for (String permission : permissionCodes) {
            write("INSERT INTO user_permission_override (user_id, permission_id, effect, reason) "
                    + "SELECT ?, id, 'GRANT', 'Step 3.9 Phase 2 test' FROM access_permission WHERE permission_code = ?", user.getId(), permission);
        }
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

    private String page(MockHttpSession web, String path) throws Exception {
        MvcResult r = mvc.perform(get(java.net.URI.create(path)).session(web)).andReturn();
        assertThat(r.getResponse().getStatus()).as(path).isEqualTo(200);
        return r.getResponse().getContentAsString();
    }

    private MvcResult postAs(MockHttpSession web, String path, String... params) throws Exception {
        MockHttpServletRequestBuilder request = post(path).with(csrf()).session(web);
        for (int i = 0; i + 1 < params.length; i += 2) {
            request.param(params[i], params[i + 1]);
        }
        MvcResult r = mvc.perform(request).andReturn();
        assertThat(r.getResponse().getStatus()).as("POST " + path).isEqualTo(302);
        return r;
    }

    private static String flash(MvcResult r, String key) {
        Object value = r.getFlashMap().get(key);
        assertThat(value).as(key + " in " + r.getFlashMap()).isNotNull();
        return String.valueOf(value);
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
