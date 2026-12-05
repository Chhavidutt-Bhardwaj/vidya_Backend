package com.vidya.master.payment.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import com.vidya.common.exception.InvalidStateTransitionException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Immutable ledger record of every payment transaction initiated on the platform.
 * <p>
 * NEVER delete or directly rewrite completed records for financial audit integrity.
 */
@Entity
@Table(name = "payment_transaction")
@EntityListeners(AuditingEntityListener.class)
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PaymentTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "transaction_code", nullable = false, unique = true, length = 50)
    private String transactionCode;

    @Column(name = "school_id", nullable = false)
    private UUID schoolId;

    @Column(name = "subscription_id")
    private UUID subscriptionId;

    @Column(name = "onboarding_id")
    private UUID onboardingId;

    @Column(name = "amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, length = 10)
    private String currency = "INR";

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private PaymentStatus status = PaymentStatus.INITIATED;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_provider", nullable = false, length = 30)
    private PaymentProvider paymentProvider;

    @Column(name = "provider_transaction_id", length = 255)
    private String providerTransactionId;

    @Column(name = "provider_order_id", length = 255)
    private String providerOrderId;

    @Column(name = "idempotency_key", nullable = false, unique = true, length = 255)
    private String idempotencyKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_method", length = 30)
    private PaymentMethod paymentMethod;

    @Column(name = "failure_reason", columnDefinition = "TEXT")
    private String failureReason;

    @Column(name = "initiated_at", nullable = false)
    private Instant initiatedAt = Instant.now();

    @Column(name = "completed_at")
    private Instant completedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "raw_callback", columnDefinition = "jsonb")
    private Map<String, Object> rawCallback = new HashMap<>();

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @LastModifiedDate
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version = 0L;

    public PaymentTransaction(String transactionCode,
                              UUID schoolId,
                              UUID subscriptionId,
                              UUID onboardingId,
                              BigDecimal amount,
                              String currency,
                              PaymentProvider paymentProvider,
                              String idempotencyKey,
                              PaymentMethod paymentMethod) {
        this.transactionCode = transactionCode;
        this.schoolId = schoolId;
        this.subscriptionId = subscriptionId;
        this.onboardingId = onboardingId;
        this.amount = amount;
        this.currency = (currency != null && !currency.isBlank()) ? currency : "INR";
        this.paymentProvider = paymentProvider;
        this.idempotencyKey = idempotencyKey;
        this.paymentMethod = paymentMethod;
        this.status = PaymentStatus.INITIATED;
        this.initiatedAt = Instant.now();
    }

    /** Statuses a payment may move to from each status. REFUNDED, CANCELLED and FAILED are closed. */
    private static final Map<PaymentStatus, Set<PaymentStatus>> ALLOWED = Map.of(
            PaymentStatus.INITIATED, EnumSet.of(PaymentStatus.PENDING, PaymentStatus.SUCCESS, PaymentStatus.FAILED,
                    PaymentStatus.CANCELLED),
            PaymentStatus.PENDING, EnumSet.of(PaymentStatus.SUCCESS, PaymentStatus.FAILED, PaymentStatus.CANCELLED),
            PaymentStatus.SUCCESS, EnumSet.of(PaymentStatus.REFUNDED),
            PaymentStatus.FAILED, EnumSet.noneOf(PaymentStatus.class),
            PaymentStatus.REFUNDED, EnumSet.noneOf(PaymentStatus.class),
            PaymentStatus.CANCELLED, EnumSet.noneOf(PaymentStatus.class));

    /** Key under {@link #rawCallback} holding every callback recorded after the first one. */
    public static final String CALLBACK_EVENTS = "_events";

    /** Whether the payment may move from its current status to {@code target}. */
    public boolean canTransitionTo(PaymentStatus target) {
        return target != null && ALLOWED.getOrDefault(status, Set.of()).contains(target);
    }

    /** INITIATED or PENDING: money has neither been received nor written off. */
    public boolean isOpen() {
        return status == PaymentStatus.INITIATED || status == PaymentStatus.PENDING;
    }

    private void requireTransition(PaymentStatus target) {
        if (!canTransitionTo(target)) {
            throw new InvalidStateTransitionException("PaymentTransaction", status.name(), target.name());
        }
    }

    public void markSuccess(String providerTransactionId, PaymentMethod method, Map<String, Object> rawCallback) {
        requireTransition(PaymentStatus.SUCCESS);
        this.status = PaymentStatus.SUCCESS;
        if (providerTransactionId != null) {
            this.providerTransactionId = providerTransactionId;
        }
        if (method != null) {
            this.paymentMethod = method;
        }
        recordCallback(PaymentStatus.SUCCESS, rawCallback);
        this.completedAt = Instant.now();
        this.failureReason = null;
    }

    public void markFailed(String reason, Map<String, Object> rawCallback) {
        requireTransition(PaymentStatus.FAILED);
        this.status = PaymentStatus.FAILED;
        this.failureReason = reason;
        recordCallback(PaymentStatus.FAILED, rawCallback);
        this.completedAt = Instant.now();
    }

    /** An authenticated provider event saying the payment is in progress. */
    public void markPending(Map<String, Object> rawCallback) {
        requireTransition(PaymentStatus.PENDING);
        this.status = PaymentStatus.PENDING;
        recordCallback(PaymentStatus.PENDING, rawCallback);
    }

    /** Full refund of a successful payment. The original callback is kept; the refund is appended. */
    public void markRefunded(Map<String, Object> rawCallback) {
        requireTransition(PaymentStatus.REFUNDED);
        this.status = PaymentStatus.REFUNDED;
        recordCallback(PaymentStatus.REFUNDED, rawCallback);
    }

    public void markCancelled(String reason) {
        requireTransition(PaymentStatus.CANCELLED);
        this.status = PaymentStatus.CANCELLED;
        this.failureReason = reason;
        this.completedAt = Instant.now();
        recordCallback(PaymentStatus.CANCELLED, reason == null ? null : Map.of("reason", reason));
    }

    /**
     * Keeps every callback: the first one is stored as-is (readers such as the manual-payment confirmer look at
     * its top-level keys); each later one is appended to {@value #CALLBACK_EVENTS} with the status it produced,
     * so a refund or a later provider event never overwrites the original successful callback.
     */
    private void recordCallback(PaymentStatus resulting, Map<String, Object> callback) {
        if (callback == null || callback.isEmpty()) {
            return;
        }
        if (this.rawCallback == null || this.rawCallback.isEmpty()) {
            this.rawCallback = new LinkedHashMap<>(callback);
            return;
        }
        Map<String, Object> merged = new LinkedHashMap<>(this.rawCallback);
        List<Object> events = new ArrayList<>();
        if (merged.get(CALLBACK_EVENTS) instanceof List<?> existing) {
            events.addAll(existing);
        }
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("status", resulting.name());
        event.put("recordedAt", Instant.now().toString());
        event.put("payload", new LinkedHashMap<>(callback));
        events.add(event);
        merged.put(CALLBACK_EVENTS, events);
        this.rawCallback = merged;
    }
}
