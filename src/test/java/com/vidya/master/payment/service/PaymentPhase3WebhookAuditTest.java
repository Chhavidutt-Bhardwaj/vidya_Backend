package com.vidya.master.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vidya.master.audit.service.AdminAuditService;
import com.vidya.master.onboarding.repository.SchoolOnboardingRepository;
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
import com.vidya.master.payment.repository.PaymentLocks;
import com.vidya.master.payment.repository.PaymentTransactionRepository;
import com.vidya.master.school.repository.SchoolRepository;
import com.vidya.master.subscription.repository.SchoolSubscriptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Step 3.9 Phase 3: audit-only webhook corrections. B1 (success after FAILED), B2 (success refused for an amount or
 * currency mismatch) and B5 (unknown or unsupported events) are recorded once as ignored gateway events; the payment's
 * status never changes and no completion event is published.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PaymentPhase3WebhookAuditTest {

    private static final String RZP_SECRET = "rzp_webhook";
    private static final String CF_SECRET = "cf_secret";

    @Mock private PaymentTransactionRepository paymentRepository;
    @Mock private SchoolRepository schoolRepository;
    @Mock private SchoolSubscriptionRepository subscriptionRepository;
    @Mock private SchoolOnboardingRepository onboardingRepository;
    @Mock private AdminAuditService auditService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private PaymentLocks locks;

    private PaymentServiceImpl service;
    private PaymentTransaction tx;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper();
        RazorpayProperties rzp = new RazorpayProperties();
        rzp.setKeyId("rzp_key");
        rzp.setKeySecret("rzp_secret");
        rzp.setWebhookSecret(RZP_SECRET);
        CashfreeProperties cf = new CashfreeProperties();
        cf.setAppId("cf_app");
        cf.setSecretKey(CF_SECRET);
        PaymentGatewayRegistry registry = new PaymentGatewayRegistry(List.of(new RazorpayPaymentGateway(rzp, objectMapper),
                new CashfreePaymentGateway(cf, objectMapper), new ManualPaymentGateway()));
        service = new PaymentServiceImpl(paymentRepository, schoolRepository, subscriptionRepository, onboardingRepository,
                registry, new PaymentMapper(), eventPublisher, auditService, locks);
        when(paymentRepository.save(any(PaymentTransaction.class))).thenAnswer(inv -> inv.getArgument(0));

        tx = new PaymentTransaction("TXN-P3", UUID.randomUUID(), UUID.randomUUID(), null, new BigDecimal("1180.00"), "INR",
                PaymentProvider.RAZORPAY, "K-P3", null);
        org.springframework.test.util.ReflectionTestUtils.setField(tx, "id", UUID.randomUUID());
        tx.setProviderOrderId("order_p3");
        when(paymentRepository.findByProviderOrderId("order_p3")).thenReturn(Optional.of(tx));
        when(paymentRepository.findByProviderOrderId("cf_order_p3")).thenReturn(Optional.empty());
    }

    private WebhookProcessingResult razorpay(String event, long paise, String currency, String paymentId) {
        String body = "{\"event\":\"" + event + "\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"" + paymentId
                + "\",\"order_id\":\"order_p3\",\"amount\":" + paise + ",\"currency\":\"" + currency + "\",\"method\":\"upi\"}}}}";
        return service.processWebhook(PaymentProvider.RAZORPAY, body, Map.of("x-razorpay-signature", hex(body)));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> recordedIgnoredEvent() {
        ArgumentCaptor<Map<String, ?>> after = ArgumentCaptor.forClass(Map.class);
        verify(auditService).record(eq("PAYMENT_TRANSACTION"), eq(tx.getId()), eq(AdminAuditService.Action.UPDATE), anyMap(),
                after.capture());
        return (Map<String, Object>) after.getValue();
    }

    @Test
    @DisplayName("B1: a success after FAILED is recorded once as an ignored event; the payment stays FAILED")
    void successAfterFailure() {
        tx.markFailed("declined", Map.of("event", "payment.failed"));
        assertThat(razorpay("payment.captured", 118000, "INR", "pay_b1").getOutcome()).isEqualTo("IGNORED_TRANSITION");
        assertThat(tx.getStatus()).isEqualTo(PaymentStatus.FAILED);
        Map<String, Object> event = recordedIgnoredEvent();
        assertThat(event).containsEntry("source", "IGNORED_GATEWAY_EVENT").containsEntry("event", "SUCCESS")
                .containsEntry("outcome", "IGNORED_TRANSITION");
        assertThat(String.valueOf(event.get("reason"))).contains("recorded as failed");
        verify(eventPublisher, never()).publishEvent(any());
        verify(paymentRepository, never()).save(any());

        // a repeated delivery adds no second entry
        when(auditService.hasEntry(eq("PAYMENT_TRANSACTION"), eq(tx.getId()), anyMap())).thenReturn(true);
        razorpay("payment.captured", 118000, "INR", "pay_b1");
        verify(auditService, times(1)).record(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("B1 does not extend to REFUNDED: a replay after a refund changes nothing and records nothing")
    void replayAfterRefundUnchanged() {
        tx.markSuccess("pay_r", PaymentMethod.UPI, Map.of("event", "payment.captured"));
        tx.markRefunded(Map.of("refundId", "r1"));
        assertThat(razorpay("payment.captured", 118000, "INR", "pay_r").getOutcome()).isEqualTo("IGNORED_TRANSITION");
        assertThat(tx.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        verify(auditService, never()).record(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("B2: a success refused for an amount or currency mismatch is recorded; the payment keeps its status")
    void amountMismatchRecorded() {
        assertThat(razorpay("payment.captured", 100, "INR", "pay_b2").getOutcome()).isEqualTo("AMOUNT_MISMATCH");
        assertThat(tx.getStatus()).isEqualTo(PaymentStatus.INITIATED);
        Map<String, Object> event = recordedIgnoredEvent();
        assertThat(event).containsEntry("event", "SUCCESS").containsEntry("outcome", "AMOUNT_MISMATCH")
                .containsEntry("source", "IGNORED_GATEWAY_EVENT");
        assertThat(String.valueOf(event.get("reason"))).contains("the provider reported").contains("1180.00");
        verify(eventPublisher, never()).publishEvent(any());
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("B2 applies only to success: a failure event with a mismatched amount records nothing")
    void failureMismatchNotRecorded() {
        assertThat(razorpay("payment.failed", 100, "INR", "pay_f").getOutcome()).isEqualTo("AMOUNT_MISMATCH");
        assertThat(tx.getStatus()).isEqualTo(PaymentStatus.INITIATED);
        verify(auditService, never()).record(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("B5: unknown Razorpay events change nothing and are recorded once with their event name")
    void unknownRazorpayEvent() {
        WebhookProcessingResult r = razorpay("order.paid", 118000, "INR", "pay_u");
        assertThat(r.getStatus()).isNull();
        assertThat(r.getOutcome()).isEqualTo("UNSUPPORTED_EVENT");
        assertThat(tx.getStatus()).as("an unknown event is never read as PENDING").isEqualTo(PaymentStatus.INITIATED);
        Map<String, Object> event = recordedIgnoredEvent();
        assertThat(event).containsEntry("event", "UNSUPPORTED_EVENT").containsEntry("outcome", "UNSUPPORTED_EVENT")
                .containsEntry("providerEvent", "order.paid");
        verify(eventPublisher, never()).publishEvent(any());
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("B5: an unknown event for a FAILED, CANCELLED or REFUNDED payment leaves it closed")
    void unknownEventOnClosedPayments() {
        tx.markCancelled("replaced");
        assertThat(razorpay("refund.processed", 118000, "INR", "pay_c").getOutcome()).isEqualTo("UNSUPPORTED_EVENT");
        assertThat(tx.getStatus()).isEqualTo(PaymentStatus.CANCELLED);
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("Existing mapping kept: payment.authorized is PENDING, captured SUCCESS, failed FAILED")
    void supportedRazorpayEventsUnchanged() {
        assertThat(razorpay("payment.authorized", 118000, "INR", "pay_a").getOutcome()).isEqualTo("APPLIED");
        assertThat(tx.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(razorpay("payment.captured", 118000, "INR", "pay_a").getOutcome()).isEqualTo("APPLIED");
        assertThat(tx.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        verify(auditService, never()).record(any(), any(), eq(AdminAuditService.Action.UPDATE), any(), any());
    }

    @Test
    @DisplayName("B5: Cashfree statuses other than SUCCESS / FAILED / PENDING report no status and change nothing")
    void cashfreeUnsupportedStatus() {
        PaymentTransaction cf = new PaymentTransaction("TXN-CF3", UUID.randomUUID(), null, null, new BigDecimal("500.00"), "INR",
                PaymentProvider.CASHFREE, "K-CF3", null);
        org.springframework.test.util.ReflectionTestUtils.setField(cf, "id", UUID.randomUUID());
        cf.setProviderOrderId("cf_order_p3");
        when(paymentRepository.findByProviderOrderId("cf_order_p3")).thenReturn(Optional.of(cf));
        String ts = "1700000000";
        for (String status : List.of("USER_DROPPED", "VOID", "")) {
            String body = "{\"type\":\"PAYMENT_USER_DROPPED_WEBHOOK\",\"data\":{\"order\":{\"order_id\":\"cf_order_p3\"},"
                    + "\"payment\":{\"cf_payment_id\":\"cfp\",\"payment_status\":\"" + status + "\",\"payment_amount\":500.00,"
                    + "\"payment_currency\":\"INR\"}}}";
            var r = service.processWebhook(PaymentProvider.CASHFREE, body,
                    Map.of("x-webhook-timestamp", ts, "x-webhook-signature", b64(ts + body)));
            assertThat(r.getStatus()).as(status).isNull();
            assertThat(r.getOutcome()).isEqualTo("UNSUPPORTED_EVENT");
            assertThat(cf.getStatus()).isEqualTo(PaymentStatus.INITIATED);
        }
        String pending = "{\"data\":{\"order\":{\"order_id\":\"cf_order_p3\"},\"payment\":{\"cf_payment_id\":\"cfp\","
                + "\"payment_status\":\"PENDING\"}}}";
        assertThat(service.processWebhook(PaymentProvider.CASHFREE, pending,
                Map.of("x-webhook-timestamp", ts, "x-webhook-signature", b64(ts + pending))).getOutcome()).isEqualTo("APPLIED");
        assertThat(cf.getStatus()).isEqualTo(PaymentStatus.PENDING);
    }

    @Test
    @DisplayName("Gateway status mapping: only known events report a status")
    void statusMapping() {
        assertThat(RazorpayPaymentGateway.statusOf("payment.captured")).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(RazorpayPaymentGateway.statusOf("PAYMENT.FAILED")).isEqualTo(PaymentStatus.FAILED);
        assertThat(RazorpayPaymentGateway.statusOf("payment.authorized")).isEqualTo(PaymentStatus.PENDING);
        for (String other : List.of("order.paid", "refund.processed", "payment.dispute.created", "", "x")) {
            assertThat(RazorpayPaymentGateway.statusOf(other)).as(other).isNull();
        }
        assertThat(RazorpayPaymentGateway.statusOf(null)).isNull();
        assertThat(CashfreePaymentGateway.statusOf("success")).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(CashfreePaymentGateway.statusOf("FAILED")).isEqualTo(PaymentStatus.FAILED);
        assertThat(CashfreePaymentGateway.statusOf("PENDING")).isEqualTo(PaymentStatus.PENDING);
        for (String other : List.of("USER_DROPPED", "CANCELLED", "VOID", "FLAGGED", "NOT_ATTEMPTED", "")) {
            assertThat(CashfreePaymentGateway.statusOf(other)).as(other).isNull();
        }
    }

    private static String hex(String data) {
        return HexFormat.of().formatHex(hmac(data, RZP_SECRET));
    }

    private static String b64(String data) {
        return Base64.getEncoder().encodeToString(hmac(data, CF_SECRET));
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
