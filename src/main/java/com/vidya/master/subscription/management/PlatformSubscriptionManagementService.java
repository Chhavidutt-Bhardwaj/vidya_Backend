package com.vidya.master.subscription.management;

import com.vidya.master.subscription.dto.SchoolFeatureOverrideRequest;
import com.vidya.master.subscription.dto.SchoolFeatureOverrideResponse;
import com.vidya.master.subscription.dto.SchoolSubscriptionResponse;
import com.vidya.master.subscription.dto.SubscribeSchoolRequest;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Criteria;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Duplicate;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Overview;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Preview;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Row;
import com.vidya.master.subscription.management.SubscriptionManagementViews.SubscribeCommand;
import com.vidya.master.subscription.management.SubscriptionManagementViews.SubscribeContext;
import com.vidya.master.subscription.management.SubscriptionManagementViews.SubscriptionDetail;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Platform management of school subscriptions: the {@code /app/subscriptions} pages and the platform mutations of
 * {@code /api/v1/schools/{schoolId}/subscriptions}.
 *
 * <p>Every method is authorized here ({@link SubscriptionManagementAccess}): reads need {@code SUBSCRIPTION_READ}, changes
 * {@code SUBSCRIPTION_MANAGE}, both on a platform account. The rules themselves (eligibility, one current
 * subscription per school, pricing, state guards, audit) live in
 * {@link com.vidya.master.subscription.service.SchoolSubscriptionService}, shared with onboarding. Subscriptions are
 * addressed by id and, on the REST API, bound to the school in the URL. Changes take the expected row version
 * (optimistic locking) so a stale page never applies a change to a newer state.
 */
public interface PlatformSubscriptionManagementService {

    /** Audit entity type of school feature overrides (entity id = the school). */
    String OVERRIDE_AUDIT_ENTITY = "SCHOOL_FEATURE_OVERRIDE";

    // ------------------------------------------------------------------ pages: read

    @PreAuthorize(SubscriptionManagementAccess.READ)
    Overview overview();

    @PreAuthorize(SubscriptionManagementAccess.READ)
    Page<Row> subscriptions(Criteria criteria, Pageable pageable);

    /** Schools with more than one current subscription (reported only). */
    @PreAuthorize(SubscriptionManagementAccess.READ)
    List<Duplicate> duplicates();

    /** Plan codes that have subscriptions (directory filter). */
    @PreAuthorize(SubscriptionManagementAccess.READ)
    List<String> planCodes();

    @PreAuthorize(SubscriptionManagementAccess.READ)
    Optional<SubscriptionDetail> subscription(UUID subscriptionId);

    // ------------------------------------------------------------------ pages: prepare a change

    /** The school (by code) with the plans it may subscribe to and its current subscriptions. */
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    Optional<SubscribeContext> subscribeContext(String schoolCode);

    /** The context for changing the plan of a current subscription. */
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    SubscribeContext changePlanContext(UUID subscriptionId);

    /** Prices a selection exactly as creating it would (nothing is saved). */
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    Preview preview(UUID schoolId, SubscribeCommand command);

    // ------------------------------------------------------------------ pages: changes

    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    UUID create(UUID schoolId, SubscribeCommand command);

    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    void cancel(UUID subscriptionId, Long expectedVersion, String reason);

    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    void suspend(UUID subscriptionId, Long expectedVersion, String reason);

    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    void reactivate(UUID subscriptionId, Long expectedVersion, String reason);

    /** Renews into a new row; returns its id. */
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    UUID renew(UUID subscriptionId, Long expectedVersion, BigDecimal discount, String discountReason);

    /** Cancels the subscription and creates the replacement in one transaction (no proration); returns the new id. */
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    UUID changePlan(UUID subscriptionId, Long expectedVersion, SubscribeCommand command, String reason);

    /** Creates or updates the school's override of one feature (the school of the subscription). */
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    void saveOverride(UUID subscriptionId, String featureCode, boolean enabled, Integer usageLimit, String notes);

    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    void removeOverride(UUID subscriptionId, String featureCode, String reason);

    // ------------------------------------------------------------------ REST (response formats unchanged)

    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    SchoolSubscriptionResponse apiSubscribe(UUID schoolId, SubscribeSchoolRequest request);

    /** Cancels a subscription of {@code schoolId}; a subscription of another school is not found. */
    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    SchoolSubscriptionResponse apiCancel(UUID schoolId, UUID subscriptionId);

    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    SchoolFeatureOverrideResponse apiOverride(UUID schoolId, SchoolFeatureOverrideRequest request);

    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    void apiRemoveOverride(UUID schoolId, String featureCode);
}
