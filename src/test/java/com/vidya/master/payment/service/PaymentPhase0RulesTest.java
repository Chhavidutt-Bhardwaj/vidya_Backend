package com.vidya.master.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.master.audit.service.AdminAuditService;
import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.onboarding.entity.SchoolOnboarding;
import com.vidya.master.onboarding.repository.SchoolOnboardingRepository;
import com.vidya.master.payment.dto.InitiatePaymentRequest;
import com.vidya.master.payment.dto.ManualPaymentConfirmRequest;
import com.vidya.master.payment.dto.PaymentRefundRequest;
import com.vidya.master.payment.dto.PaymentTransactionResponse;
import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.payment.entity.PaymentTransaction;
import com.vidya.master.payment.gateway.PaymentGatewayRegistry;
import com.vidya.master.payment.gateway.cashfree.CashfreePaymentGateway;
import com.vidya.master.payment.gateway.cashfree.CashfreeProperties;
import com.vidya.master.payment.gateway.manual.ManualPaymentGateway;
import com.vidya.master.payment.gateway.model.WebhookProcessingResult;
import com.vidya.master.payment.gateway.razorpay.RazorpayPaymentGateway;
import com.vidya.master.payment.gateway.razorpay.RazorpayProperties;
import com.vidya.master.payment.mapper.PaymentMapper;
import com.vidya.master.payment.repository.PaymentTransactionRepository;
import com.vidya.master.school.entity.School;
import com.vidya.master.school.repository.SchoolRepository;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.SchoolSubscription;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.master.subscription.repository.SchoolSubscriptionRepository;
import com.vidya.master.workflow.event.PaymentCompletedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Step 3.9 Phase 0: payment security and correctness rules (D1–D4, D8, D11), unit level. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PaymentPhase0RulesTest {

    private static final String RZP_WEBHOOK_SECRET = "rzp_webhook";
    private static final String CF_SECRET = "cf_secret";

    @Mock private PaymentTransactionRepository paymentRepository;
    @Mock private SchoolRepository schoolRepository;
    @Mock private SchoolSubscriptionRepository subscriptionRepository;
    @Mock private SchoolOnboardingRepository onboardingRepository;
    @Mock private AdminAuditService auditService;
    @Mock private ApplicationEventPublisher eventPublisher;

    private PaymentServiceImpl service;
    private UUID schoolId;
    private SchoolSubscription subscription;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper();
        RazorpayProperties rzp = new RazorpayProperties();
        rzp.setKeyId("rzp_key");
        rzp.setKeySecret("rzp_secret");
        rzp.setWebhookSecret(RZP_WEBHOOK_SECRET);
        CashfreeProperties cf = new CashfreeProperties();
        cf.setAppId("cf_app");
        cf.setSecretKey(CF_SECRET);
        PaymentGatewayRegistry registry = new PaymentGatewayRegistry(List.of(new RazorpayPaymentGateway(rzp, objectMapper),
                new CashfreePaymentGateway(cf, objectMapper), new ManualPaymentGateway()));
        service = new PaymentServiceImpl(paymentRepository, schoolRepository, subscriptionRepository, onboardingRepository,
                registry, new PaymentMapper(), eventPublisher, auditService, org.mockito.Mockito.mock(com.vidya.master.payment.repository.PaymentLocks.class));

        schoolId = UUID.randomUUID();
        when(schoolRepository.existsById(any())).thenReturn(true);
        when(paymentRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        when(paymentRepository.save(any(PaymentTransaction.class))).thenAnswer(inv -> inv.getArgument(0));
        subscription = registerSubscription(schoolId, "1180.00", SubscriptionStatus.ACTIVE);
        when(subscriptionRepository.findBySchoolIdOrderByCreatedAtDesc(schoolId)).thenReturn(List.of(subscription));
    }

    private SchoolSubscription registerSubscription(UUID school, String amount, SubscriptionStatus status) {
        SchoolSubscription sub = new SchoolSubscription("SUB-" + UUID.randomUUID().toString().substring(0, 8), school, null,
                "PLAN", 1, LocalDate.now(), LocalDate.now().plusYears(1), BillingCycle.ANNUAL, new BigDecimal(amount),
                BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal(amount), "INR", status, true, null);
        ReflectionTestUtils.setField(sub, "id", UUID.randomUUID());
        ReflectionTestUtils.setField(sub, "createdAt", Instant.now());
        when(subscriptionRepository.findById(sub.getId())).thenReturn(Optional.of(sub));
        return sub;
    }

    private SchoolOnboarding onboarding(UUID school, OnboardingStatus status) {
        SchoolOnboarding o = mock(SchoolOnboarding.class);
        School s = mock(School.class);
        when(s.getId()).thenReturn(school);
        UUID id = UUID.randomUUID();
        when(o.getId()).thenReturn(id);
        when(o.getSchool()).thenReturn(s);
        when(o.getStatus()).thenReturn(status);
        when(o.getOnboardingCode()).thenReturn("ONB-" + id.toString().substring(0, 6));
        when(onboardingRepository.findById(id)).thenReturn(Optional.of(o));
        return o;
    }

    private InitiatePaymentRequest.InitiatePaymentRequestBuilder request() {
        return InitiatePaymentRequest.builder().schoolId(schoolId).subscriptionId(subscription.getId())
                .paymentProvider(PaymentProvider.RAZORPAY).idempotencyKey("KEY-" + UUID.randomUUID());
    }

    // ================================================================== D2: initiation

    @Nested
    @DisplayName("D2: amounts and links come from the server")
    class Initiation {

        @Test
        @DisplayName("the amount and currency are the subscription's, not the caller's")
        void amountFromSubscription() {
            var response = service.initiatePayment(request().build());
            assertThat(response.getAmount()).isEqualByComparingTo("1180.00");
            assertThat(response.getCurrency()).isEqualTo("INR");
        }

        @Test
        @DisplayName("a different amount or currency in the request is refused")
        void callerAmountCannotOverride() {
            assertThatThrownBy(() -> service.initiatePayment(request().amount(new BigDecimal("1.00")).build()))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("does not match");
            assertThatThrownBy(() -> service.initiatePayment(request().currency("USD").build()))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("currency");
            // The same value with a different scale or case is accepted
            assertThat(service.initiatePayment(request().amount(new BigDecimal("1180")).currency("inr").build()).getAmount())
                    .isEqualByComparingTo("1180.00");
            verify(paymentRepository, times(2)).flush();
        }

        @Test
        @DisplayName("a subscription is required")
        void subscriptionRequired() {
            assertThatThrownBy(() -> service.initiatePayment(request().subscriptionId(null).amount(new BigDecimal("10")).build()))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("subscription");
            verify(paymentRepository, never()).save(any());
        }

        @Test
        @DisplayName("another school's subscription is refused")
        void crossSchoolSubscription() {
            SchoolSubscription other = registerSubscription(UUID.randomUUID(), "99.00", SubscriptionStatus.ACTIVE);
            assertThatThrownBy(() -> service.initiatePayment(request().subscriptionId(other.getId()).build()))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("does not belong to this school");
            verify(paymentRepository, never()).save(any());
        }

        @Test
        @DisplayName("a replaced (cancelled) subscription is refused")
        void staleSubscription() {
            SchoolSubscription old = registerSubscription(schoolId, "500.00", SubscriptionStatus.CANCELLED);
            when(subscriptionRepository.findBySchoolIdOrderByCreatedAtDesc(schoolId)).thenReturn(List.of(subscription, old));
            assertThatThrownBy(() -> service.initiatePayment(request().subscriptionId(old.getId()).build()))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("not the school's current subscription");
        }

        @Test
        @DisplayName("an already-paid subscription is refused")
        void alreadyPaid() {
            when(paymentRepository.existsBySubscriptionIdAndStatus(subscription.getId(), PaymentStatus.SUCCESS)).thenReturn(true);
            assertThatThrownBy(() -> service.initiatePayment(request().build()))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("already been paid");
        }

        @Test
        @DisplayName("another school's onboarding application is refused (planted transaction)")
        void crossSchoolOnboarding() {
            SchoolOnboarding victim = onboarding(UUID.randomUUID(), OnboardingStatus.PAYMENT_PENDING);
            assertThatThrownBy(() -> service.initiatePayment(request().onboardingId(victim.getId()).build()))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("does not belong to this school");
            verify(paymentRepository, never()).save(any());
        }

        @Test
        @DisplayName("an application that is not awaiting payment is refused")
        void onboardingNotAwaitingPayment() {
            SchoolOnboarding done = onboarding(schoolId, OnboardingStatus.PAYMENT_COMPLETED);
            assertThatThrownBy(() -> service.initiatePayment(request().onboardingId(done.getId()).build()))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("not awaiting payment");
        }

        @Test
        @DisplayName("an idempotency key reused for a different attempt is a conflict")
        void idempotencyKeyOtherAttempt() {
            PaymentTransaction existing = new PaymentTransaction("TXN-1", schoolId, subscription.getId(), null,
                    new BigDecimal("1180.00"), "INR", PaymentProvider.RAZORPAY, "KEY-SAME", null);
            when(paymentRepository.findByIdempotencyKey("KEY-SAME")).thenReturn(Optional.of(existing));
            // same attempt: returned
            assertThat(service.initiatePayment(request().idempotencyKey("KEY-SAME").build()).getTransactionCode()).isEqualTo("TXN-1");
            // other provider or other subscription: conflict
            assertThatThrownBy(() -> service.initiatePayment(request().idempotencyKey("KEY-SAME")
                    .paymentProvider(PaymentProvider.CASHFREE).build())).isInstanceOf(DuplicateResourceException.class);
            assertThatThrownBy(() -> service.initiatePayment(request().idempotencyKey("KEY-SAME")
                    .subscriptionId(UUID.randomUUID()).build())).isInstanceOf(DuplicateResourceException.class);
        }
    }

    // ================================================================== D11: unique keys

    @Test
    @DisplayName("D11: a unique-key conflict on flush becomes a 409, other integrity errors are not hidden")
    void uniqueKeyConflicts() {
        doThrow(integrity("uq_payment_idempotency_key")).when(paymentRepository).flush();
        assertThatThrownBy(() -> service.initiatePayment(request().build()))
                .isInstanceOf(DuplicateResourceException.class).hasMessageContaining("idempotency key");

        doThrow(integrity("public.uq_payment_provider_txn")).when(paymentRepository).flush();
        assertThatThrownBy(() -> service.initiatePayment(request().build()))
                .isInstanceOf(DuplicateResourceException.class).hasMessageContaining("reference");

        doThrow(integrity("fk_payment_transaction_school")).when(paymentRepository).flush();
        assertThatThrownBy(() -> service.initiatePayment(request().build()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private static DataIntegrityViolationException integrity(String constraint) {
        return new DataIntegrityViolationException("conflict",
                new org.hibernate.exception.ConstraintViolationException("duplicate", new SQLException("dup"), constraint));
    }

    // ================================================================== D2: manual confirmation

    @Test
    @DisplayName("D2: manual confirmation re-checks the payment's school, subscription and application")
    void manualConfirmationChecksLinks() {
        SchoolOnboarding victim = onboarding(UUID.randomUUID(), OnboardingStatus.PAYMENT_PENDING);
        // A transaction of this school pointing at another school's application (as a planted one would)
        PaymentTransaction planted = new PaymentTransaction("TXN-PLANT", schoolId, subscription.getId(), victim.getId(),
                new BigDecimal("1180.00"), "INR", PaymentProvider.MANUAL, "K-PLANT", null);
        when(paymentRepository.findByTransactionCode("TXN-PLANT")).thenReturn(Optional.of(planted));
        assertThatThrownBy(() -> service.confirmManualPayment(ManualPaymentConfirmRequest.builder()
                .transactionCode("TXN-PLANT").paymentMethod(PaymentMethod.NEFT).referenceNumber("UTR-1").build()))
                .isInstanceOf(BusinessException.class);
        assertThat(planted.getStatus()).isEqualTo(PaymentStatus.INITIATED);

        // A transaction whose amount is not the subscription's
        PaymentTransaction wrongAmount = new PaymentTransaction("TXN-AMT", schoolId, subscription.getId(), null,
                new BigDecimal("1.00"), "INR", PaymentProvider.MANUAL, "K-AMT", null);
        when(paymentRepository.findByTransactionCode("TXN-AMT")).thenReturn(Optional.of(wrongAmount));
        assertThatThrownBy(() -> service.confirmManualPayment(ManualPaymentConfirmRequest.builder()
                .transactionCode("TXN-AMT").paymentMethod(PaymentMethod.NEFT).referenceNumber("UTR-2").build()))
                .isInstanceOf(BusinessException.class).hasMessageContaining("costs");
        assertThat(wrongAmount.getStatus()).isEqualTo(PaymentStatus.INITIATED);
        verify(eventPublisher, never()).publishEvent(any());
    }

    // ================================================================== D3 / D4: webhooks

    @Nested
    @DisplayName("D3/D4: webhooks")
    class Webhooks {

        private PaymentTransaction tx;

        @BeforeEach
        void openPayment() {
            tx = new PaymentTransaction("TXN-W", schoolId, subscription.getId(), null, new BigDecimal("1180.00"), "INR",
                    PaymentProvider.RAZORPAY, "K-W", null);
            tx.setProviderOrderId("order_rzp_w");
            when(paymentRepository.findByProviderOrderId("order_rzp_w")).thenReturn(Optional.of(tx));
        }

        private WebhookProcessingResult razorpay(String event, long paise, String currency, String paymentId) {
            String body = "{\"event\":\"" + event + "\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"" + paymentId
                    + "\",\"order_id\":\"order_rzp_w\",\"amount\":" + paise + ",\"currency\":\"" + currency
                    + "\",\"method\":\"upi\"}}}}";
            return service.processWebhook(PaymentProvider.RAZORPAY, body,
                    Map.of("x-razorpay-signature", hmacHex(body, RZP_WEBHOOK_SECRET)));
        }

        @Test
        @DisplayName("a matching captured event settles once; a repeat fires no second completion event")
        void successOnce() {
            assertThat(razorpay("payment.captured", 118000, "INR", "pay_1").getOutcome()).isEqualTo("APPLIED");
            assertThat(tx.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
            assertThat(razorpay("payment.captured", 118000, "INR", "pay_1").getOutcome()).isEqualTo("DUPLICATE");
            verify(eventPublisher, times(1)).publishEvent(any(PaymentCompletedEvent.class));
        }

        @Test
        @DisplayName("amount or currency mismatch never settles the payment")
        void mismatchRefused() {
            assertThat(razorpay("payment.captured", 100, "INR", "pay_2").getOutcome()).isEqualTo("AMOUNT_MISMATCH");
            assertThat(razorpay("payment.captured", 118000, "USD", "pay_2").getOutcome()).isEqualTo("AMOUNT_MISMATCH");
            assertThat(tx.getStatus()).isEqualTo(PaymentStatus.INITIATED);
            verify(eventPublisher, never()).publishEvent(any());
        }

        @Test
        @DisplayName("a captured event without an amount never settles the payment")
        void missingAmountRefused() {
            String body = "{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_3\",\"order_id\":\"order_rzp_w\"}}}}";
            var r = service.processWebhook(PaymentProvider.RAZORPAY, body, Map.of("x-razorpay-signature", hmacHex(body, RZP_WEBHOOK_SECRET)));
            assertThat(r.getOutcome()).isEqualTo("AMOUNT_MISMATCH");
            assertThat(tx.getStatus()).isEqualTo(PaymentStatus.INITIATED);
        }

        @Test
        @DisplayName("a replay after a refund or a cancellation leaves the payment closed")
        void replayAfterClosed() {
            tx.markSuccess("pay_4", PaymentMethod.UPI, Map.of("event", "payment.captured"));
            tx.markRefunded(Map.of("refundId", "r1"));
            assertThat(razorpay("payment.captured", 118000, "INR", "pay_4").getOutcome()).isEqualTo("IGNORED_TRANSITION");
            assertThat(razorpay("payment.failed", 118000, "INR", "pay_4").getOutcome()).isEqualTo("IGNORED_TRANSITION");
            assertThat(tx.getStatus()).isEqualTo(PaymentStatus.REFUNDED);

            PaymentTransaction cancelled = new PaymentTransaction("TXN-C", schoolId, subscription.getId(), null,
                    new BigDecimal("1180.00"), "INR", PaymentProvider.RAZORPAY, "K-C", null);
            cancelled.markCancelled("replaced");
            when(paymentRepository.findByProviderOrderId("order_rzp_w")).thenReturn(Optional.of(cancelled));
            assertThat(razorpay("payment.captured", 118000, "INR", "pay_5").getOutcome()).isEqualTo("IGNORED_TRANSITION");
            assertThat(cancelled.getStatus()).isEqualTo(PaymentStatus.CANCELLED);
            verify(eventPublisher, never()).publishEvent(any());
            verify(paymentRepository, never()).save(any());
        }

        @Test
        @DisplayName("an unsigned or forged webhook changes nothing")
        void forgedRefused() {
            String body = "{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"p\",\"order_id\":\"order_rzp_w\",\"amount\":118000,\"currency\":\"INR\"}}}}";
            assertThat(service.processWebhook(PaymentProvider.RAZORPAY, body, Map.of()).isHandled()).isFalse();
            assertThat(service.processWebhook(PaymentProvider.RAZORPAY, body,
                    Map.of("x-razorpay-signature", hmacHex(body, "guess"))).isHandled()).isFalse();
            assertThat(tx.getStatus()).isEqualTo(PaymentStatus.INITIATED);
            verify(paymentRepository, never()).findByProviderOrderId(any());
        }

        @Test
        @DisplayName("a webhook from another provider does not touch the payment")
        void providerMismatch() {
            String body = "{\"type\":\"PAYMENT_SUCCESS_WEBHOOK\",\"data\":{\"order\":{\"order_id\":\"order_rzp_w\",\"order_amount\":1180.00,"
                    + "\"order_currency\":\"INR\"},\"payment\":{\"cf_payment_id\":\"cf1\",\"payment_status\":\"SUCCESS\","
                    + "\"payment_amount\":1180.00,\"payment_currency\":\"INR\"}}}";
            String ts = "1700000000";
            var r = service.processWebhook(PaymentProvider.CASHFREE, body,
                    Map.of("x-webhook-timestamp", ts, "x-webhook-signature", hmacBase64(ts + body, CF_SECRET)));
            assertThat(r.getOutcome()).isEqualTo("PROVIDER_MISMATCH");
            assertThat(tx.getStatus()).isEqualTo(PaymentStatus.INITIATED);
        }

        @Test
        @DisplayName("an authenticated failure moves an open payment to FAILED, audited")
        void failureApplied() {
            assertThat(razorpay("payment.failed", 118000, "INR", "pay_6").getOutcome()).isEqualTo("APPLIED");
            assertThat(tx.getStatus()).isEqualTo(PaymentStatus.FAILED);
            verify(auditService).record(any(), any(), any(), any(), any());
            verify(eventPublisher, never()).publishEvent(any());
        }
    }

    @Test
    @DisplayName("D4: Cashfree amounts are compared exactly and a missing status is not success")
    void cashfreeAmounts() {
        PaymentTransaction tx = new PaymentTransaction("TXN-CF", schoolId, subscription.getId(), null,
                new BigDecimal("1180.10"), "INR", PaymentProvider.CASHFREE, "K-CF", null);
        tx.setProviderOrderId("cf_order_1");
        when(paymentRepository.findByProviderOrderId("cf_order_1")).thenReturn(Optional.of(tx));
        String ts = "1700000000";

        String noStatus = "{\"data\":{\"order\":{\"order_id\":\"cf_order_1\"},\"payment\":{\"cf_payment_id\":\"c0\"}}}";
        service.processWebhook(PaymentProvider.CASHFREE, noStatus,
                Map.of("x-webhook-timestamp", ts, "x-webhook-signature", hmacBase64(ts + noStatus, CF_SECRET)));
        assertThat(tx.getStatus()).isNotEqualTo(PaymentStatus.SUCCESS);

        String body = "{\"data\":{\"order\":{\"order_id\":\"cf_order_1\"},\"payment\":{\"cf_payment_id\":\"c1\","
                + "\"payment_status\":\"SUCCESS\",\"payment_amount\":1180.1,\"payment_currency\":\"INR\"}}}";
        var r = service.processWebhook(PaymentProvider.CASHFREE, body,
                Map.of("x-webhook-timestamp", ts, "x-webhook-signature", hmacBase64(ts + body, CF_SECRET)));
        assertThat(r.getAmount()).isEqualByComparingTo("1180.10");
        assertThat(r.getOutcome()).isEqualTo("APPLIED");
        assertThat(tx.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
    }

    // ================================================================== refunds and transitions

    @Test
    @DisplayName("partial refunds are refused; nothing changes")
    void partialRefundRefused() {
        PaymentTransaction tx = new PaymentTransaction("TXN-R", schoolId, subscription.getId(), null,
                new BigDecimal("1180.00"), "INR", PaymentProvider.MANUAL, "K-R", null);
        tx.markSuccess("UTR-R", PaymentMethod.NEFT, Map.of("referenceNumber", "UTR-R"));
        when(paymentRepository.findByTransactionCode("TXN-R")).thenReturn(Optional.of(tx));
        assertThatThrownBy(() -> service.refundPayment(PaymentRefundRequest.builder().transactionCode("TXN-R")
                .amount(new BigDecimal("100.00")).reason("partial").build()))
                .isInstanceOf(BusinessException.class).hasMessageContaining("full refunds");
        assertThat(tx.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
    }

    @Test
    @DisplayName("closed payments never reopen; invalid transitions leave the payment unchanged")
    void entityTransitions() {
        PaymentTransaction tx = new PaymentTransaction("TXN-T", schoolId, null, null, BigDecimal.TEN, "INR",
                PaymentProvider.RAZORPAY, "K-T", null);
        tx.markFailed("declined", Map.of("e", 1));
        assertThatThrownBy(() -> tx.markSuccess("p", null, Map.of())).isInstanceOf(InvalidStateTransitionException.class);
        assertThat(tx.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThatThrownBy(() -> tx.markRefunded(Map.of())).isInstanceOf(InvalidStateTransitionException.class);
        assertThatThrownBy(() -> tx.markCancelled("x")).isInstanceOf(InvalidStateTransitionException.class);
        assertThat(tx.getFailureReason()).isEqualTo("declined");
        assertThat(tx.getRawCallback()).containsEntry("e", 1);
    }

    @Test
    @DisplayName("D8: only open payments are cancelled; settled ones are untouched")
    void cancelOnlyOpen() {
        PaymentTransaction open = new PaymentTransaction("TXN-O", schoolId, subscription.getId(), null,
                new BigDecimal("1180.00"), "INR", PaymentProvider.MANUAL, "K-O", null);
        PaymentTransaction paid = new PaymentTransaction("TXN-P", schoolId, subscription.getId(), null,
                new BigDecimal("1180.00"), "INR", PaymentProvider.MANUAL, "K-P", null);
        paid.markSuccess("UTR-P", PaymentMethod.NEFT, Map.of("referenceNumber", "UTR-P"));
        when(paymentRepository.findBySubscriptionId(subscription.getId())).thenReturn(List.of(open, paid));

        assertThat(service.cancelOpenPaymentsForSubscription(subscription.getId(), "replaced")).isEqualTo(1);
        assertThat(open.getStatus()).isEqualTo(PaymentStatus.CANCELLED);
        assertThat(open.getFailureReason()).isEqualTo("replaced");
        assertThat(paid.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(paid.getRawCallback()).doesNotContainKey(PaymentTransaction.CALLBACK_EVENTS);
    }

    @Test
    @DisplayName("D10: REST responses carry neither the raw callback nor the idempotency key")
    void responseHidesInternals() {
        PaymentTransaction tx = new PaymentTransaction("TXN-V", schoolId, null, null, BigDecimal.TEN, "INR",
                PaymentProvider.MANUAL, "SECRET-KEY", null);
        tx.markSuccess("UTR-V", PaymentMethod.NEFT, Map.of("confirmedBy", UUID.randomUUID().toString(), "notes", "internal"));
        when(paymentRepository.findByTransactionCode("TXN-V")).thenReturn(Optional.of(tx));
        PaymentTransactionResponse response = service.getTransactionByCode("TXN-V");
        String json;
        try {
            json = new ObjectMapper().findAndRegisterModules().writeValueAsString(response);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        assertThat(json).doesNotContain("rawCallback", "idempotencyKey", "SECRET-KEY", "internal", "confirmedBy");
        assertThat(json).contains("TXN-V", "UTR-V");
    }

    private static String hmacHex(String data, String secret) {
        return HexFormat.of().formatHex(hmac(data, secret));
    }

    private static String hmacBase64(String data, String secret) {
        return Base64.getEncoder().encodeToString(hmac(data, secret));
    }

    private static byte[] hmac(String data, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
