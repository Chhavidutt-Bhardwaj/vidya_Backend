package com.vidya.integration.payments;

import com.jayway.jsonpath.JsonPath;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.onboarding.repository.OnboardingActivityRepository;
import com.vidya.master.onboarding.repository.SchoolOnboardingRepository;
import com.vidya.master.payment.dto.InitiatePaymentRequest;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.payment.entity.PaymentTransaction;
import com.vidya.master.payment.repository.PaymentTransactionRepository;
import com.vidya.master.payment.service.PaymentService;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.SchoolSubscription;
import com.vidya.master.subscription.entity.SubscriptionPlan;
import com.vidya.master.subscription.repository.SchoolSubscriptionRepository;
import com.vidya.master.subscription.repository.SubscriptionPlanRepository;
import com.vidya.master.payment.service.PaymentRules;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.jwt.JwtTokenProvider;
import com.vidya.security.repository.PlatformUserRepository;
import com.vidya.security.session.service.SessionService;
import com.vidya.tenant.datasource.CredentialResolver;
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
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Step 3.9 Phase 0 — payment security and correctness against real PostgreSQL and Redis, through the real
 * security filter chain (JWT, method security). Razorpay is simulated: orders are local, but signatures are real
 * HMACs with the test secrets below.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@Testcontainers
class PaymentSecurityPostgresIntegrationTest {

    private static final String PG_USER = "postgres";
    private static final String PG_PASS = "postgres";
    private static final String RZP_KEY_SECRET = "rzp_it_secret";
    private static final String RZP_WEBHOOK_SECRET = "rzp_it_webhook";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("vidya_master").withUsername(PG_USER).withPassword(PG_PASS);

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("vidya.datasource.master.url", POSTGRES::getJdbcUrl);
        r.add("vidya.datasource.master.username", () -> PG_USER);
        r.add("vidya.datasource.master.password", () -> PG_PASS);
        r.add("vidya.provisioning.admin.url",
                () -> "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/postgres");
        r.add("vidya.provisioning.admin.username", () -> PG_USER);
        r.add("vidya.provisioning.admin.password", () -> PG_PASS);
        r.add("vidya.provisioning.tenant-db.host", POSTGRES::getHost);
        r.add("vidya.provisioning.tenant-db.port", () -> POSTGRES.getMappedPort(5432));
        r.add("vidya.redis.host", REDIS::getHost);
        r.add("vidya.redis.port", () -> REDIS.getMappedPort(6379));
        r.add("spring.data.redis.host", REDIS::getHost);
        r.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        r.add("vidya.security.jwt.secret", () -> "payments-phase0-test-secret-key-that-is-at-least-256-bits-long!!");
        r.add("vidya.payment.razorpay.key-secret", () -> RZP_KEY_SECRET);
        r.add("vidya.payment.razorpay.webhook-secret", () -> RZP_WEBHOOK_SECRET);
    }

    @TestConfiguration
    static class TestCredentialsConfig {
        @Bean
        @Primary
        CredentialResolver testCredentialResolver() {
            return key -> switch (key) {
                case "TENANT_DB_USER" -> "vidya_tenant_app";
                case "TENANT_DB_PASS" -> "tenant_app_pw";
                default -> throw new IllegalStateException("Unknown credential " + key);
            };
        }
    }

    @Autowired private WebApplicationContext context;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private SessionService sessionService;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private PlatformUserRepository userRepository;
    @Autowired private SchoolOnboardingRepository onboardingRepository;
    @Autowired private OnboardingActivityRepository activityRepository;
    @Autowired private SubscriptionPlanRepository planRepository;
    @Autowired private SchoolSubscriptionRepository subscriptionRepository;
    @Autowired private PaymentTransactionRepository paymentRepository;
    @Autowired private PaymentService paymentService;
    @Autowired @Qualifier("masterTransactionManager") private PlatformTransactionManager masterTx;
    @Autowired private com.vidya.security.access.service.EffectiveAccessService effectiveAccessService;
    @Autowired private com.vidya.security.access.repository.AccessPermissionRepository permissionRepository;
    @Autowired private com.vidya.security.access.repository.UserPermissionOverrideRepository overrideRepository;

    private MockMvc mvc;
    private PlatformUser platformAdmin;
    private String adminToken;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class),
                        context.getBean(com.vidya.tenant.resolver.TenantResolutionFilter.class))
                .build();
        platformAdmin = createUser(PlatformRole.PLATFORM_ADMIN, null);
        adminToken = token(platformAdmin);
    }

    // ================================================================== D1

    @Test
    @DisplayName("D1: verification needs access to the payment's school; refused verification changes nothing; success is applied once")
    void verifyAuthorizationAndIdempotency() throws Exception {
        UUID onbA = verifiedWithPlan("D1 School A");
        UUID onbB = verifiedWithPlan("D1 School B");
        Map<String, String> payB = initiateOnboardingPayment(onbB, "RAZORPAY");
        String txn = payB.get("transactionCode");
        String order = payB.get("providerOrderId");
        String ownerA = token(createUser(PlatformRole.SCHOOL_OWNER, schoolIdOf(onbA)));
        String ownerB = token(createUser(PlatformRole.SCHOOL_OWNER, schoolIdOf(onbB)));
        String signed = verifyBody(txn, order, "pay_d1", hmacHex(order + "|pay_d1", RZP_KEY_SECRET));

        // Another school's user cannot touch the payment, even with a valid signature; unknown codes look the same
        assertThat(status(post("/api/v1/payments/verify").contentType(MediaType.APPLICATION_JSON).content(signed), ownerA))
                .isEqualTo(403);
        assertThat(status(post("/api/v1/payments/verify").contentType(MediaType.APPLICATION_JSON)
                .content(verifyBody("TXN-DOES-NOT-EXIST", order, "p", "s")), ownerA)).isEqualTo(403);
        assertThat(tx(txn).getStatus()).isEqualTo(PaymentStatus.INITIATED);

        // The payment's own school with a forged signature: refused, and the payment is NOT marked FAILED
        assertThat(status(post("/api/v1/payments/verify").contentType(MediaType.APPLICATION_JSON)
                .content(verifyBody(txn, order, "pay_d1", hmacHex(order + "|pay_d1", "guess"))), ownerB)).isEqualTo(422);
        assertThat(tx(txn).getStatus()).isEqualTo(PaymentStatus.INITIATED);
        assertThat(tx(txn).getFailureReason()).isNull();

        // A valid signature from the payment's school settles it and completes the onboarding payment step
        assertThat(status(post("/api/v1/payments/verify").contentType(MediaType.APPLICATION_JSON).content(signed), ownerB))
                .isEqualTo(200);
        assertThat(tx(txn).getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(statusOf(onbB)).isEqualTo(OnboardingStatus.PAYMENT_COMPLETED);

        // Repeating it changes nothing and records no second completion
        assertThat(status(post("/api/v1/payments/verify").contentType(MediaType.APPLICATION_JSON).content(signed), ownerB))
                .isEqualTo(200);
        assertThat(activityCount(onbB, "PAYMENT_COMPLETED")).isEqualTo(1);
        assertThat(auditStatuses(tx(txn).getId())).containsExactly("CREATE:INITIATED", "STATUS_CHANGE:SUCCESS");
    }

    // ================================================================== D2

    @Test
    @DisplayName("D2: /initiate is platform-only; amount, currency and links are checked against the subscription")
    void initiateValidation() throws Exception {
        UUID onbA = verifiedWithPlan("D2 School A");
        UUID onbB = verifiedWithPlan("D2 School B");
        UUID schoolA = schoolIdOf(onbA);
        UUID schoolB = schoolIdOf(onbB);
        SchoolSubscription subA = currentSubscription(schoolA);
        SchoolSubscription subB = currentSubscription(schoolB);
        String ownerA = token(createUser(PlatformRole.SCHOOL_OWNER, schoolA));
        String accountsA = token(createUser(PlatformRole.ACCOUNTS, schoolA));

        // School accounts hold PAYMENT_CREATE but initiating a payment directly is a platform operation
        String planted = initiateBody(schoolA, subA.getId(), onbB, "MANUAL", "K-PLANT-" + shortId(), "1.00");
        for (String t : List.of(ownerA, accountsA)) {
            assertThat(status(post("/api/v1/payments/initiate").contentType(MediaType.APPLICATION_JSON).content(planted), t))
                    .isEqualTo(403);
        }
        // Platform: another school's application (planted transaction), another school's subscription,
        // a lower amount or another currency are all refused
        assertThat(status(post("/api/v1/payments/initiate").contentType(MediaType.APPLICATION_JSON)
                .content(initiateBody(schoolA, subA.getId(), onbB, "MANUAL", "K-" + shortId(), null)), adminToken)).isEqualTo(422);
        assertThat(status(post("/api/v1/payments/initiate").contentType(MediaType.APPLICATION_JSON)
                .content(initiateBody(schoolA, subB.getId(), null, "MANUAL", "K-" + shortId(), null)), adminToken)).isEqualTo(422);
        assertThat(status(post("/api/v1/payments/initiate").contentType(MediaType.APPLICATION_JSON)
                .content(initiateBody(schoolA, subA.getId(), onbA, "MANUAL", "K-" + shortId(), "1.00")), adminToken)).isEqualTo(422);
        assertThat(status(post("/api/v1/payments/initiate").contentType(MediaType.APPLICATION_JSON)
                .content(initiateBody(schoolA, subA.getId(), onbA, "MANUAL", "K-" + shortId(), null).replace("}", ",\"currency\":\"USD\"}")),
                adminToken)).isEqualTo(422);
        assertThat(paymentRepository.findByOnboardingId(onbB)).isEmpty();
        assertThat(paymentRepository.findByOnboardingId(onbA)).isEmpty();

        // Without an amount, the subscription's is used
        MvcResult ok = perform(post("/api/v1/payments/initiate").contentType(MediaType.APPLICATION_JSON)
                .content(initiateBody(schoolA, subA.getId(), onbA, "MANUAL", "K-OK-" + shortId(), null)), adminToken);
        assertThat(ok.getResponse().getStatus()).as(ok.getResponse().getContentAsString()).isEqualTo(201);
        PaymentTransaction created = tx(JsonPath.read(ok.getResponse().getContentAsString(), "$.data.transactionCode"));
        assertThat(created.getAmount()).isEqualByComparingTo(subA.getFinalAmount());
        assertThat(created.getSubscriptionId()).isEqualTo(subA.getId());
    }

    // ================================================================== D3 / D4

    @Test
    @DisplayName("D3/D4: webhook amount checks; replay after refund cannot restore SUCCESS; full refunds only")
    void webhookReplayAndRefund() throws Exception {
        UUID onb = verifiedWithPlan("D3 School");
        Map<String, String> pay = initiateOnboardingPayment(onb, "RAZORPAY");
        String txn = pay.get("transactionCode");
        String order = pay.get("providerOrderId");
        BigDecimal amount = tx(txn).getAmount();
        long paise = amount.movePointRight(2).longValueExact();

        // Wrong amount or currency: nothing changes
        assertThat(webhookOutcome(captured(order, "pay_d3", paise - 1, "INR"))).isEqualTo("AMOUNT_MISMATCH");
        assertThat(webhookOutcome(captured(order, "pay_d3", paise, "USD"))).isEqualTo("AMOUNT_MISMATCH");
        assertThat(tx(txn).getStatus()).isEqualTo(PaymentStatus.INITIATED);
        assertThat(statusOf(onb)).isEqualTo(OnboardingStatus.PAYMENT_PENDING);

        // Matching capture: applied once; a duplicate fires no second completion
        String capture = captured(order, "pay_d3", paise, "INR");
        assertThat(webhookOutcome(capture)).isEqualTo("APPLIED");
        assertThat(webhookOutcome(capture)).isEqualTo("DUPLICATE");
        assertThat(statusOf(onb)).isEqualTo(OnboardingStatus.PAYMENT_COMPLETED);
        assertThat(activityCount(onb, "PAYMENT_COMPLETED")).isEqualTo(1);

        // Partial refund refused; full refund accepted
        assertThat(status(post("/api/v1/payments/refund").contentType(MediaType.APPLICATION_JSON)
                .content("{\"transactionCode\":\"" + txn + "\",\"amount\":1.00,\"reason\":\"partial\"}"), adminToken)).isEqualTo(422);
        assertThat(tx(txn).getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(status(post("/api/v1/payments/refund").contentType(MediaType.APPLICATION_JSON)
                .content("{\"transactionCode\":\"" + txn + "\",\"amount\":" + amount.toPlainString() + ",\"reason\":\"duplicate\"}"),
                adminToken)).isEqualTo(200);
        assertThat(tx(txn).getStatus()).isEqualTo(PaymentStatus.REFUNDED);

        // Replaying the genuine capture (and a failure) cannot reverse the refund
        assertThat(webhookOutcome(capture)).isEqualTo("IGNORED_TRANSITION");
        assertThat(webhookOutcome(capture.replace("payment.captured", "payment.failed"))).isEqualTo("IGNORED_TRANSITION");
        PaymentTransaction after = tx(txn);
        assertThat(after.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(after.getAmount()).isEqualByComparingTo(amount);
        assertThat(activityCount(onb, "PAYMENT_COMPLETED")).isEqualTo(1);
        // The original successful callback is preserved; the refund is appended
        assertThat(after.getRawCallback()).containsEntry("event", "payment.captured");
        assertThat((List<?>) after.getRawCallback().get(PaymentTransaction.CALLBACK_EVENTS)).hasSize(1);
        // Audit: creation, the refused mismatched successes (Step 3.9 Phase 3 B2: one ignored-event entry for provider payment
        // pay_d3, no status change), webhook success (SYSTEM actor), refund (admin). The REFUNDED replays record nothing.
        assertThat(auditStatuses(after.getId()))
                .containsExactly("CREATE:INITIATED", "UPDATE:null", "STATUS_CHANGE:SUCCESS", "STATUS_CHANGE:REFUNDED");
        assertThat(auditActor(after.getId(), "SUCCESS")).isEqualTo("SYSTEM");
        assertThat(auditActor(after.getId(), "REFUNDED")).isEqualTo("PLATFORM_USER");

        // A forged webhook is not even looked up
        mvc.perform(post("/api/v1/webhooks/payments/razorpay").contentType(MediaType.APPLICATION_JSON).content(capture)
                .header("X-Razorpay-Signature", "forged")).andReturn();
        assertThat(tx(txn).getStatus()).isEqualTo(PaymentStatus.REFUNDED);
    }

    // ================================================================== D8

    @Test
    @DisplayName("D8: plan reselection cancels the old open payment; a late success for it cannot advance onboarding; new key per subscription")
    void staleOnboardingPayments() throws Exception {
        UUID onb = verifiedWithPlan("D8 School");
        Map<String, String> first = initiateOnboardingPayment(onb, "RAZORPAY");
        // Retrying the same attempt is idempotent
        assertThat(initiateOnboardingPayment(onb, "RAZORPAY").get("transactionCode")).isEqualTo(first.get("transactionCode"));
        PaymentTransaction old = tx(first.get("transactionCode"));
        long oldPaise = old.getAmount().movePointRight(2).longValueExact();

        // Reselecting the plan replaces the unpaid subscription and cancels its open payment
        expectOk(post("/api/v1/onboarding/" + onb + "/select-plan").contentType(MediaType.APPLICATION_JSON)
                .content("{\"planId\":\"" + activePlan().getId() + "\"}"));
        assertThat(statusOf(onb)).isEqualTo(OnboardingStatus.PLAN_SELECTED);
        assertThat(tx(old.getTransactionCode()).getStatus()).isEqualTo(PaymentStatus.CANCELLED);

        // A late (genuine) success for the cancelled payment is ignored and does not advance onboarding
        assertThat(webhookOutcome(captured(old.getProviderOrderId(), "pay_late", oldPaise, "INR"))).isEqualTo("IGNORED_TRANSITION");
        assertThat(tx(old.getTransactionCode()).getStatus()).isEqualTo(PaymentStatus.CANCELLED);
        assertThat(statusOf(onb)).isEqualTo(OnboardingStatus.PLAN_SELECTED);

        // The default key now names the new subscription, so a new attempt is created (it used to collide)
        Map<String, String> second = initiateOnboardingPayment(onb, "RAZORPAY");
        assertThat(second.get("transactionCode")).isNotEqualTo(first.get("transactionCode"));
        PaymentTransaction fresh = tx(second.get("transactionCode"));
        assertThat(fresh.getSubscriptionId()).isNotEqualTo(old.getSubscriptionId());
        assertThat(fresh.getSubscriptionId()).isEqualTo(currentSubscription(schoolIdOf(onb)).getId());

        // Waiving the payment cancels the remaining open payment
        expectOk(post("/api/v1/onboarding/" + onb + "/payment/waive").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"pilot\"}"));
        assertThat(tx(fresh.getTransactionCode()).getStatus()).isEqualTo(PaymentStatus.CANCELLED);
        assertThat(auditStatuses(fresh.getId())).containsExactly("CREATE:INITIATED", "STATUS_CHANGE:CANCELLED");
        // Historical (closed) payments keep their amounts
        assertThat(tx(old.getTransactionCode()).getAmount()).isEqualByComparingTo(old.getAmount());
    }

    // ================================================================== manual confirmation: platform accounts only

    @Test
    @DisplayName("Manual confirm: needs PAYMENT_MANUAL_CONFIRM and a platform account; denials change nothing")
    void manualConfirmRequiresPlatformAccount() throws Exception {
        UUID onb = verifiedWithPlan("MC School");
        String txn = initiateOnboardingPayment(onb, "MANUAL").get("transactionCode");
        UUID paymentId = tx(txn).getId();
        String body = "{\"transactionCode\":\"" + txn + "\",\"paymentMethod\":\"NEFT\",\"referenceNumber\":\"UTR-MC-"
                + shortId() + "\"}";

        // A platform account without the permission
        PlatformUser staff = createUser(PlatformRole.PLATFORM_STAFF, null);
        assertThat(effectiveAccessService.resolveFresh(staff).hasPermission("PAYMENT_MANUAL_CONFIRM")).isFalse();
        // Non-platform accounts that DO hold the permission, through a GRANT override
        PlatformUser community = createUser(PlatformRole.COMMUNITY_ADMIN, null);
        grant(community, "PAYMENT_MANUAL_CONFIRM");
        assertThat(effectiveAccessService.resolveFresh(community).hasPermission("PAYMENT_MANUAL_CONFIRM"))
                .as("the community account really holds the permission, so only the platform-account rule refuses it").isTrue();
        PlatformUser owner = createUser(PlatformRole.SCHOOL_OWNER, schoolIdOf(onb));
        grant(owner, "PAYMENT_MANUAL_CONFIRM");

        for (PlatformUser denied : List.of(staff, community, owner)) {
            MvcResult r = perform(post("/api/v1/payments/manual/confirm").contentType(MediaType.APPLICATION_JSON).content(body),
                    token(denied));
            assertThat(r.getResponse().getStatus()).as(denied.getPlatformRole() + ": " + r.getResponse().getContentAsString())
                    .isEqualTo(403);
        }
        // Nothing changed and no payment audit entry was written by the denied requests
        assertThat(tx(txn).getStatus()).isEqualTo(PaymentStatus.INITIATED);
        assertThat(tx(txn).getProviderTransactionId()).isNull();
        assertThat(statusOf(onb)).isEqualTo(OnboardingStatus.PAYMENT_PENDING);
        assertThat(auditStatuses(paymentId)).containsExactly("CREATE:INITIATED");

        // An authorized platform account confirms it; the confirmation is audited with that user
        assertThat(status(post("/api/v1/payments/manual/confirm").contentType(MediaType.APPLICATION_JSON).content(body), adminToken))
                .isEqualTo(200);
        assertThat(tx(txn).getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(statusOf(onb)).isEqualTo(OnboardingStatus.PAYMENT_COMPLETED);
        assertThat(auditStatuses(paymentId)).containsExactly("CREATE:INITIATED", "STATUS_CHANGE:SUCCESS");
        assertThat(auditActor(paymentId, "SUCCESS")).isEqualTo("PLATFORM_USER");
    }

    private void grant(PlatformUser user, String permission) {
        overrideRepository.save(new com.vidya.security.access.entity.UserPermissionOverride(user.getId(),
                permissionRepository.findByCode(permission).orElseThrow(),
                com.vidya.security.access.entity.UserPermissionOverride.Effect.GRANT, "Phase 0 test", null, platformAdmin.getId()));
        effectiveAccessService.evict(user.getId());
    }

    // ================================================================== D10

    @Test
    @DisplayName("D10: school-facing responses omit the raw callback and the idempotency key; access stays per school")
    void responsesOmitInternals() throws Exception {
        UUID onb = verifiedWithPlan("D10 School");
        UUID other = verifiedWithPlan("D10 Other");
        String txn = initiateOnboardingPayment(onb, "MANUAL").get("transactionCode");
        expectOk(post("/api/v1/payments/manual/confirm").contentType(MediaType.APPLICATION_JSON)
                .content("{\"transactionCode\":\"" + txn + "\",\"paymentMethod\":\"NEFT\",\"referenceNumber\":\"UTR-D10-"
                        + shortId() + "\",\"notes\":\"internal note\"}"));
        String owner = token(createUser(PlatformRole.SCHOOL_OWNER, schoolIdOf(onb)));

        MvcResult list = perform(get("/api/v1/payments/school/" + schoolIdOf(onb)), owner);
        MvcResult one = perform(get("/api/v1/payments/" + txn), owner);
        for (MvcResult r : List.of(list, one)) {
            String body = r.getResponse().getContentAsString();
            assertThat(r.getResponse().getStatus()).isEqualTo(200);
            assertThat(body).contains(txn).doesNotContain("rawCallback", "idempotencyKey", "internal note", "confirmedBy");
        }
        assertThat(status(get("/api/v1/payments/school/" + schoolIdOf(other)), owner)).isEqualTo(403);
        // Internally the callback is still recorded (it names the confirming user)
        assertThat(String.valueOf(tx(txn).getRawCallback().get("confirmedBy"))).isEqualTo(platformAdmin.getId().toString());
    }

    // ================================================================== D11

    @Test
    @DisplayName("D11: a reused payment reference is a 409 and the confirmation is rolled back")
    void duplicateReferenceIs409() throws Exception {
        UUID onb1 = verifiedWithPlan("D11 School One");
        UUID onb2 = verifiedWithPlan("D11 School Two");
        String txn1 = initiateOnboardingPayment(onb1, "MANUAL").get("transactionCode");
        String txn2 = initiateOnboardingPayment(onb2, "MANUAL").get("transactionCode");
        String reference = "UTR-DUP-" + shortId();
        expectOk(post("/api/v1/payments/manual/confirm").contentType(MediaType.APPLICATION_JSON)
                .content("{\"transactionCode\":\"" + txn1 + "\",\"paymentMethod\":\"NEFT\",\"referenceNumber\":\"" + reference + "\"}"));

        MvcResult dup = perform(post("/api/v1/payments/manual/confirm").contentType(MediaType.APPLICATION_JSON)
                .content("{\"transactionCode\":\"" + txn2 + "\",\"paymentMethod\":\"NEFT\",\"referenceNumber\":\"" + reference + "\"}"),
                adminToken);
        assertThat(dup.getResponse().getStatus()).as(dup.getResponse().getContentAsString()).isEqualTo(409);
        assertThat(dup.getResponse().getContentAsString()).contains("reference is already recorded");
        // Rolled back: payment open, onboarding still waiting, no status-change audit row
        assertThat(tx(txn2).getStatus()).isEqualTo(PaymentStatus.INITIATED);
        assertThat(statusOf(onb2)).isEqualTo(OnboardingStatus.PAYMENT_PENDING);
        assertThat(auditStatuses(tx(txn2).getId())).containsExactly("CREATE:INITIATED");
    }

    @Test
    @DisplayName("D11: two concurrent initiations with the same key create one payment; the loser gets a conflict")
    void concurrentDuplicateInitiation() throws Exception {
        UUID onb = verifiedWithPlan("D11 Race School");
        UUID schoolId = schoolIdOf(onb);
        SchoolSubscription sub = currentSubscription(schoolId);
        String key = "K-RACE-" + shortId();
        InitiatePaymentRequest request = InitiatePaymentRequest.builder().schoolId(schoolId).subscriptionId(sub.getId())
                .onboardingId(onb).paymentProvider(PaymentProvider.MANUAL).idempotencyKey(key).build();

        CountDownLatch firstInserted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // First request: inserts and keeps its transaction open until released
            Future<String> first = pool.submit(() -> new TransactionTemplate(masterTx).execute(s -> {
                String code = paymentService.initiatePayment(request).getTransactionCode();
                firstInserted.countDown();
                try {
                    releaseFirst.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return code;
            }));
            assertThat(firstInserted.await(30, TimeUnit.SECONDS)).isTrue();
            // Second request: does not see the uncommitted row, so it inserts too and waits on the unique index
            Future<String> second = pool.submit(() -> paymentService.initiatePayment(request).getTransactionCode());
            waitForLockWait();
            releaseFirst.countDown();

            String winner = first.get(30, TimeUnit.SECONDS);
            assertThatThrownBy(() -> second.get(30, TimeUnit.SECONDS)).hasCauseInstanceOf(DuplicateResourceException.class);
            assertThat(paymentRepository.findByIdempotencyKey(key)).get()
                    .extracting(PaymentTransaction::getTransactionCode).isEqualTo(winner);
            assertThat(paymentRepository.findByOnboardingId(onb)).hasSize(1);
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
        // A later retry with the same key returns the committed payment (idempotent)
        assertThat(paymentService.initiatePayment(request).getTransactionCode())
                .isEqualTo(paymentRepository.findByIdempotencyKey(key).orElseThrow().getTransactionCode());
    }

    /** Waits until some session of the master database is blocked on a lock (the second insert). */
    private static void waitForLockWait() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        try (Connection c = DriverManager.getConnection(POSTGRES.getJdbcUrl(), PG_USER, PG_PASS);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'")) {
            while (System.nanoTime() < deadline) {
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    if (rs.getInt(1) > 0) {
                        return;
                    }
                }
                Thread.sleep(50);
            }
        }
        throw new AssertionError("The second initiation never waited on the first one's lock");
    }

    // ================================================================== helpers

    private Map<String, String> initiateOnboardingPayment(UUID onboardingId, String provider) throws Exception {
        MvcResult r = perform(post("/api/v1/onboarding/" + onboardingId + "/payment/initiate").contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentProvider\":\"" + provider + "\",\"paymentMethod\":\"" + ("MANUAL".equals(provider) ? "NEFT" : "UPI") + "\"}"),
                adminToken);
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        String body = r.getResponse().getContentAsString();
        return Map.of("transactionCode", JsonPath.read(body, "$.data.transactionCode"),
                "providerOrderId", JsonPath.read(body, "$.data.providerOrderId"));
    }

    private static String initiateBody(UUID schoolId, UUID subscriptionId, UUID onboardingId, String provider, String key,
                                       String amount) {
        StringBuilder sb = new StringBuilder("{\"schoolId\":\"" + schoolId + "\",\"subscriptionId\":\"" + subscriptionId + "\"");
        if (onboardingId != null) {
            sb.append(",\"onboardingId\":\"").append(onboardingId).append('"');
        }
        if (amount != null) {
            sb.append(",\"amount\":").append(amount);
        }
        return sb.append(",\"paymentProvider\":\"").append(provider).append("\",\"paymentMethod\":\"NEFT\",\"idempotencyKey\":\"")
                .append(key).append("\"}").toString();
    }

    private static String verifyBody(String txn, String order, String paymentId, String signature) {
        return "{\"transactionCode\":\"" + txn + "\",\"providerOrderId\":\"" + order + "\",\"providerPaymentId\":\""
                + paymentId + "\",\"providerSignature\":\"" + signature + "\"}";
    }

    private static String captured(String order, String paymentId, long paise, String currency) {
        return "{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"" + paymentId
                + "\",\"order_id\":\"" + order + "\",\"amount\":" + paise + ",\"currency\":\"" + currency
                + "\",\"method\":\"upi\",\"status\":\"captured\"}}}}";
    }

    private String webhookOutcome(String body) throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/webhooks/payments/razorpay").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-Razorpay-Signature", hmacHex(body, RZP_WEBHOOK_SECRET))).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        return JsonPath.read(r.getResponse().getContentAsString(), "$.data.outcome");
    }

    private UUID verifiedWithPlan(String schoolName) throws Exception {
        String body = "{\"source\":\"DIRECT\",\"schoolName\":\"" + schoolName + " " + shortId() + "\","
                + "\"email\":\"school-" + shortId() + "@example.org\",\"phone\":\"9876543210\","
                + "\"city\":\"Pune\",\"state\":\"MH\",\"primaryBoard\":\"STATE\",\"contactPersonName\":\"Principal Rao\"}";
        MvcResult r = perform(post("/api/v1/onboarding").contentType(MediaType.APPLICATION_JSON).content(body), adminToken);
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(201);
        UUID id = UUID.fromString(JsonPath.read(r.getResponse().getContentAsString(), "$.data.id"));
        expectOk(post("/api/v1/onboarding/" + id + "/submit"));
        expectOk(post("/api/v1/onboarding/" + id + "/verify").contentType(MediaType.APPLICATION_JSON)
                .content("{\"verified\":true,\"notes\":\"docs ok\"}"));
        expectOk(post("/api/v1/onboarding/" + id + "/select-plan").contentType(MediaType.APPLICATION_JSON)
                .content("{\"planId\":\"" + activePlan().getId() + "\"}"));
        return id;
    }

    private void expectOk(MockHttpServletRequestBuilder request) throws Exception {
        MvcResult r = perform(request, adminToken);
        assertThat(r.getResponse().getStatus())
                .as("%s %s -> %s", r.getRequest().getMethod(), r.getRequest().getRequestURI(), r.getResponse().getContentAsString())
                .isEqualTo(200);
    }

    private MvcResult perform(MockHttpServletRequestBuilder request, String bearer) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + bearer)).andReturn();
    }

    private int status(MockHttpServletRequestBuilder request, String bearer) throws Exception {
        return perform(request, bearer).getResponse().getStatus();
    }

    private PaymentTransaction tx(String code) {
        return paymentRepository.findByTransactionCode(code).orElseThrow();
    }

    private OnboardingStatus statusOf(UUID onboardingId) {
        return onboardingRepository.findById(onboardingId).orElseThrow().getStatus();
    }

    private UUID schoolIdOf(UUID onboardingId) throws Exception {
        MvcResult r = perform(get("/api/v1/onboarding/" + onboardingId), adminToken);
        return UUID.fromString(JsonPath.read(r.getResponse().getContentAsString(), "$.data.schoolId"));
    }

    private SchoolSubscription currentSubscription(UUID schoolId) {
        return PaymentRules.currentSubscription(subscriptionRepository.findBySchoolIdOrderByCreatedAtDesc(schoolId)).orElseThrow();
    }

    private long activityCount(UUID onboardingId, String action) {
        return activityRepository.findByOnboardingIdOrderByCreatedAtDesc(onboardingId).stream()
                .filter(a -> action.equals(a.getAction())).count();
    }

    private SubscriptionPlan activePlan() {
        return planRepository.findAll().stream().filter(p -> p.getStatus() == PlanStatus.ACTIVE)
                .filter(p -> p.getBasePrice() != null && p.getBasePrice().signum() > 0)
                .findFirst().orElseThrow(() -> new AssertionError("No paid ACTIVE subscription plan seeded"));
    }

    /** "ACTION:newStatus" of every audit row of a payment, oldest first. */
    private static List<String> auditStatuses(UUID paymentId) throws Exception {
        List<String> rows = new ArrayList<>();
        try (Connection c = DriverManager.getConnection(POSTGRES.getJdbcUrl(), PG_USER, PG_PASS);
             PreparedStatement ps = c.prepareStatement("SELECT action, new_value->>'status' FROM audit_log "
                     + "WHERE entity_type = 'PAYMENT_TRANSACTION' AND entity_id = ? ORDER BY created_at, id")) {
            ps.setObject(1, paymentId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(rs.getString(1) + ":" + rs.getString(2));
                }
            }
        }
        return rows;
    }

    private static String auditActor(UUID paymentId, String newStatus) throws Exception {
        try (Connection c = DriverManager.getConnection(POSTGRES.getJdbcUrl(), PG_USER, PG_PASS);
             PreparedStatement ps = c.prepareStatement("SELECT performed_by_type FROM audit_log WHERE entity_type = "
                     + "'PAYMENT_TRANSACTION' AND entity_id = ? AND new_value->>'status' = ?")) {
            ps.setObject(1, paymentId);
            ps.setString(2, newStatus);
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
                return rs.getString(1);
            }
        }
    }

    private PlatformUser createUser(PlatformRole role, UUID schoolId) {
        String id = shortId();
        PlatformUser user = new PlatformUser("USR-" + id.toUpperCase(), role.name().toLowerCase() + "-" + id + "@example.org",
                passwordEncoder.encode(UUID.randomUUID() + "Aa1!"), "Test", role.name(), "+919800000000", role, schoolId);
        return userRepository.save(user);
    }

    private String token(PlatformUser user) {
        UUID sessionId = sessionService.open(user, null, Instant.now().plus(Duration.ofHours(1))).getId();
        return jwtTokenProvider.generateAccessToken(user.getId(), user.getEmail(), user.getUserCode(),
                user.getPlatformRole().name(), user.getSchoolId(), null, sessionId);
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

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
