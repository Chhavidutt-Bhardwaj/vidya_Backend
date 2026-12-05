package com.vidya.master.subscription.service;

import com.vidya.master.subscription.dto.SchoolSubscriptionResponse;
import com.vidya.master.subscription.dto.SubscribeSchoolRequest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Service managing school subscriptions and lifecycle transitions.
 *
 * <p>Shared by the platform subscription pages and REST API (through
 * {@link com.vidya.master.subscription.management.PlatformSubscriptionManagementService}, which adds the platform
 * authorization) and by onboarding plan selection. It enforces the rules every caller must follow:
 * <ul>
 *   <li><b>Eligibility</b> ({@link SubscriptionRules}): new subscriptions only on ACTIVE plans in effect, for the
 *       plan's own billing cycle, and custom plans only for their school. Existing subscriptions are never
 *       re-validated.</li>
 *   <li><b>One current subscription per school</b> ({@link SubscriptionRules#CURRENT}), checked under a
 *       per-school advisory lock. A school that already has several (older data) is reported, not changed, and
 *       cannot get another until they are resolved.</li>
 *   <li><b>Pricing</b> ({@link SubscriptionPricing}), shared with the quote calculator.</li>
 *   <li><b>Audit</b> of every change, in the same transaction.</li>
 * </ul>
 */
public interface SchoolSubscriptionService {

    /** Audit entity type of subscription changes. */
    String AUDIT_ENTITY = "SCHOOL_SUBSCRIPTION";

    SchoolSubscriptionResponse subscribeSchool(SubscribeSchoolRequest request);

    /**
     * As {@link #subscribeSchool(SubscribeSchoolRequest)}; {@code origin} is recorded in the audit trail
     * (for example {@code PLATFORM}, {@code ONBOARDING} or {@code CHANGE_PLAN from SUB-…}).
     */
    SchoolSubscriptionResponse subscribeSchool(SubscribeSchoolRequest request, String origin);

    SchoolSubscriptionResponse getActiveSubscriptionForSchool(UUID schoolId);

    Page<SchoolSubscriptionResponse> getSubscriptionHistory(UUID schoolId, Pageable pageable);

    SchoolSubscriptionResponse cancelSubscription(UUID subscriptionId);

    /** Cancels a current subscription (any status except CANCELLED and EXPIRED); the reason is audited. */
    SchoolSubscriptionResponse cancelSubscription(UUID subscriptionId, String reason);

    /**
     * Activates a TRIAL, PAYMENT_PENDING or PAST_DUE subscription. CANCELLED and EXPIRED subscriptions are never
     * revived; a SUSPENDED one is brought back with {@link #reactivateSubscription}.
     */
    SchoolSubscriptionResponse activateSubscription(UUID subscriptionId);

    /** ACTIVE or PAST_DUE to SUSPENDED. The school loses the plan's features while suspended; dates are unchanged. */
    SchoolSubscriptionResponse suspendSubscription(UUID subscriptionId, String reason);

    /** SUSPENDED to ACTIVE only. Dates are not extended. */
    SchoolSubscriptionResponse reactivateSubscription(UUID subscriptionId, String reason);

    /**
     * Starts the next period as a new subscription row on the same plan version (ACTIVE or DEPRECATED, never
     * ARCHIVED). The renewed subscription keeps its terms; if it is still current it is closed as EXPIRED.
     * Allowed from {@value SubscriptionRules#RENEWAL_WINDOW_DAYS} days before its end date.
     */
    SchoolSubscriptionResponse renewSubscription(UUID subscriptionId, BigDecimal discountAmount, String discountReason);

    /** Takes the per-school advisory lock for the rest of the current transaction. */
    void lockSchool(UUID schoolId);

    /**
     * The current subscription of each given school (see {@link com.vidya.master.subscription.dto.SubscriptionSummary}),
     * in one query. Schools without any subscription are absent from the map.
     */
    java.util.Map<UUID, com.vidya.master.subscription.dto.SubscriptionSummary> getCurrentSubscriptions(
            java.util.Collection<UUID> schoolIds);
}
