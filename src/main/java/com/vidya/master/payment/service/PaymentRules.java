package com.vidya.master.payment.service;

import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.payment.entity.PaymentTransaction;
import com.vidya.master.subscription.entity.SchoolSubscription;
import com.vidya.master.subscription.service.SubscriptionRules;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Rules shared by every payment path (REST, onboarding, manual confirmation, gateway verification and webhooks),
 * so they are defined once.
 */
public final class PaymentRules {

    /** Onboarding statuses in which a payment may be created or confirmed for the application. */
    public static final Set<OnboardingStatus> AWAITING_PAYMENT =
            EnumSet.of(OnboardingStatus.PLAN_SELECTED, OnboardingStatus.PAYMENT_PENDING);

    /**
     * A gateway payment may be cancelled by platform staff only once it is this old (from {@code initiated_at}), still
     * INITIATED and without a provider payment id: the customer has had a day to pay, and no provider event has been
     * recorded for it. Manual payments may be cancelled at any age.
     */
    public static final Duration GATEWAY_CANCEL_AFTER = Duration.ofHours(24);

    /** Longest cancellation or refund reason. */
    public static final int REASON_MAX = 500;
    /** Longest bank reference / UTR / cheque number, and offline refund reference. */
    public static final int REFERENCE_MAX = 100;
    /** Longest staff note on a manual confirmation. */
    public static final int NOTES_MAX = 1000;
    /** Most attempts (keys) tried when looking for a fresh idempotency key. */
    static final int MAX_ATTEMPTS = 50;

    private PaymentRules() {
    }

    /**
     * Why platform staff may not cancel this payment now, or null when they may. Only open payments are cancelled:
     * SUCCESS, FAILED, REFUNDED and CANCELLED never are. A manual payment may be cancelled at any age. A gateway payment
     * must still be INITIATED (a PENDING one may be completing at the provider), must have no provider payment id, and
     * must be at least {@link #GATEWAY_CANCEL_AFTER} old.
     */
    public static String cancellationRefusal(PaymentTransaction payment, Instant now) {
        if (!payment.isOpen()) {
            return "Only an open (initiated or pending) payment can be cancelled; this one is "
                    + payment.getStatus().name().toLowerCase(java.util.Locale.ROOT) + ".";
        }
        if (payment.getPaymentProvider() == PaymentProvider.MANUAL) {
            return null;
        }
        if (payment.getStatus() != PaymentStatus.INITIATED) {
            return "A gateway payment that is pending at the provider cannot be cancelled here.";
        }
        if (payment.getProviderTransactionId() != null && !payment.getProviderTransactionId().isBlank()) {
            return "The gateway has already reported a payment id for this payment, so it cannot be cancelled here.";
        }
        if (payment.getInitiatedAt() == null || payment.getInitiatedAt().plus(GATEWAY_CANCEL_AFTER).isAfter(now)) {
            return "A gateway payment can be cancelled only when it is at least 24 hours old.";
        }
        return null;
    }

    /**
     * A fresh idempotency key for a new payment attempt built from {@code base}: the first of {@code base},
     * {@code base-R2}, {@code base-R3} ... that is unused or names a payment that is not closed by cancellation or
     * failure. A retry of an attempt that is still open therefore gets that attempt back, while a new attempt after a
     * cancelled or failed one gets a new key instead of the closed payment. The sequence is deterministic, so two
     * concurrent requests compute the same key and the unique key lets only one of them create a payment.
     */
    public static String freshAttemptKey(String base, Function<String, Optional<PaymentTransaction>> byKey) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            String key = attempt == 1 ? base : base + "-R" + attempt;
            Optional<PaymentTransaction> existing = byKey.apply(key);
            if (existing == null || existing.isEmpty() || !closedAttempt(existing.get().getStatus())) {
                return key;
            }
        }
        throw new com.vidya.common.exception.BusinessException(com.vidya.common.api.ApiResponseCode.BUSINESS_ERROR,
                "Too many payment attempts have been made for this subscription. Contact platform support.");
    }

    private static boolean closedAttempt(PaymentStatus status) {
        return status == PaymentStatus.CANCELLED || status == PaymentStatus.FAILED;
    }

    /**
     * The school's current subscription: the newest one in a {@link SubscriptionRules#CURRENT} status. A school holds
     * at most one, so "newest" only matters for data written before that rule.
     */
    public static Optional<SchoolSubscription> currentSubscription(Collection<SchoolSubscription> subscriptions) {
        if (subscriptions == null) {
            return Optional.empty();
        }
        return subscriptions.stream()
                .filter(s -> s.getStatus() != null && SubscriptionRules.CURRENT.contains(s.getStatus()))
                .max(Comparator.comparing(SchoolSubscription::getCreatedAt,
                        Comparator.nullsFirst(Comparator.<Instant>naturalOrder())));
    }

    /**
     * Default idempotency key of an onboarding payment attempt. It names the subscription (a new plan selection
     * creates a new subscription, so a new key) and the provider; a retry of the same attempt reuses it.
     */
    public static String onboardingIdempotencyKey(String onboardingCode, String subscriptionCode, PaymentProvider provider) {
        return "ONB-PAY-" + onboardingCode + "-" + subscriptionCode + "-" + provider.name();
    }

    /** Decimal comparison of two amounts; scale is ignored (1180 equals 1180.00). */
    public static boolean sameAmount(BigDecimal a, BigDecimal b) {
        return a != null && b != null && a.compareTo(b) == 0;
    }

    /** Case-insensitive currency comparison of trimmed codes. */
    public static boolean sameCurrency(String a, String b) {
        return a != null && b != null && a.strip().equalsIgnoreCase(b.strip());
    }
}
