package com.vidya.master.payment.service;

import com.vidya.common.exception.BusinessException;
import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.payment.entity.PaymentTransaction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Step 3.9 Phase 2: the cancellation rule and the fresh-attempt key, shared by the payment service and the payment page. */
class PaymentOperationRulesTest {

    private static final Instant NOW = Instant.parse("2026-12-03T10:00:00Z");

    @Test
    @DisplayName("Manual payments: any age while INITIATED or PENDING")
    void manual() {
        assertThat(PaymentRules.cancellationRefusal(payment(PaymentProvider.MANUAL, PaymentStatus.INITIATED, NOW, null), NOW)).isNull();
        assertThat(PaymentRules.cancellationRefusal(payment(PaymentProvider.MANUAL, PaymentStatus.PENDING, NOW, null), NOW)).isNull();
    }

    @Test
    @DisplayName("Gateway payments: INITIATED, no provider payment id, at least 24 hours old (inclusive)")
    void gateway() {
        Instant day = NOW.minus(Duration.ofHours(24));
        assertThat(PaymentRules.cancellationRefusal(payment(PaymentProvider.RAZORPAY, PaymentStatus.INITIATED, day, null), NOW)).isNull();
        assertThat(PaymentRules.cancellationRefusal(payment(PaymentProvider.RAZORPAY, PaymentStatus.INITIATED, day.plusSeconds(1), null), NOW))
                .contains("24 hours");
        assertThat(PaymentRules.cancellationRefusal(payment(PaymentProvider.CASHFREE, PaymentStatus.INITIATED, day, "pay_1"), NOW))
                .contains("payment id");
        assertThat(PaymentRules.cancellationRefusal(payment(PaymentProvider.CASHFREE, PaymentStatus.INITIATED, day, "  "), NOW)).isNull();
        assertThat(PaymentRules.cancellationRefusal(payment(PaymentProvider.RAZORPAY, PaymentStatus.PENDING, day.minusSeconds(999), null), NOW))
                .contains("pending");
        assertThat(PaymentRules.GATEWAY_CANCEL_AFTER).isEqualTo(Duration.ofHours(24));
    }

    @Test
    @DisplayName("Closed payments are never cancellable, whatever the provider")
    void closed() {
        for (PaymentStatus st : new PaymentStatus[]{PaymentStatus.SUCCESS, PaymentStatus.FAILED, PaymentStatus.REFUNDED, PaymentStatus.CANCELLED}) {
            for (PaymentProvider pr : new PaymentProvider[]{PaymentProvider.MANUAL, PaymentProvider.RAZORPAY}) {
                assertThat(PaymentRules.cancellationRefusal(payment(pr, st, NOW.minus(Duration.ofDays(9)), null), NOW))
                        .as(pr + " " + st).startsWith("Only an open");
            }
        }
    }

    @Test
    @DisplayName("Fresh attempt key: the base while unused or open; the next free key after cancelled or failed attempts")
    void freshAttemptKey() {
        Map<String, PaymentTransaction> keys = new HashMap<>();
        assertThat(PaymentRules.freshAttemptKey("K", k -> Optional.ofNullable(keys.get(k)))).isEqualTo("K");
        keys.put("K", payment(PaymentProvider.MANUAL, PaymentStatus.INITIATED, NOW, null));
        assertThat(PaymentRules.freshAttemptKey("K", k -> Optional.ofNullable(keys.get(k)))).as("retry of the open attempt").isEqualTo("K");
        keys.put("K", payment(PaymentProvider.MANUAL, PaymentStatus.CANCELLED, NOW, null));
        assertThat(PaymentRules.freshAttemptKey("K", k -> Optional.ofNullable(keys.get(k)))).isEqualTo("K-R2");
        keys.put("K-R2", payment(PaymentProvider.MANUAL, PaymentStatus.FAILED, NOW, null));
        assertThat(PaymentRules.freshAttemptKey("K", k -> Optional.ofNullable(keys.get(k)))).isEqualTo("K-R3");
        keys.put("K-R3", payment(PaymentProvider.MANUAL, PaymentStatus.SUCCESS, NOW, null));
        assertThat(PaymentRules.freshAttemptKey("K", k -> Optional.ofNullable(keys.get(k)))).as("a paid attempt is returned").isEqualTo("K-R3");
        assertThatThrownBy(() -> PaymentRules.freshAttemptKey("Z",
                k -> Optional.of(payment(PaymentProvider.MANUAL, PaymentStatus.CANCELLED, NOW, null))))
                .isInstanceOf(BusinessException.class).hasMessageContaining("Too many payment attempts");
    }

    private static PaymentTransaction payment(PaymentProvider provider, PaymentStatus status, Instant initiatedAt, String providerTxnId) {
        PaymentTransaction p = new PaymentTransaction("TXN-R", UUID.randomUUID(), UUID.randomUUID(), null, new BigDecimal("10.00"),
                "INR", provider, "IDEM-" + UUID.randomUUID(), PaymentMethod.NEFT);
        ReflectionTestUtils.setField(p, "status", status);
        ReflectionTestUtils.setField(p, "initiatedAt", initiatedAt);
        ReflectionTestUtils.setField(p, "providerTransactionId", providerTxnId);
        return p;
    }
}
