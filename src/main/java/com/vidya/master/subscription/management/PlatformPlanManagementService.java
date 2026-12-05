package com.vidya.master.subscription.management;

import com.vidya.master.subscription.dto.CreateSubscriptionPlanRequest;
import com.vidya.master.subscription.dto.CustomSchoolPlanRequest;
import com.vidya.master.subscription.dto.SubscriptionPlanResponse;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.PlanTier;
import com.vidya.master.subscription.management.PlanManagementViews.CatalogGroup;
import com.vidya.master.subscription.management.PlanManagementViews.Comparison;
import com.vidya.master.subscription.management.PlanManagementViews.Criteria;
import com.vidya.master.subscription.management.PlanManagementViews.CustomPlanContext;
import com.vidya.master.subscription.management.PlanManagementViews.Overview;
import com.vidya.master.subscription.management.PlanManagementViews.PlanDetail;
import com.vidya.master.subscription.management.PlanManagementViews.PlanRow;
import com.vidya.master.subscription.management.PlanManagementViews.PlanTerms;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Subscription Plan Management for the platform: the plan directory, plan versions, drafts, publishing,
 * deprecation, new versions, custom school plans and comparison, for the {@code /app/plans} pages and the
 * platform endpoints of {@code /api/v1/subscription-plans}.
 *
 * <p>Every method is authorized here ({@link PlanManagementAccess}: {@code SUBSCRIPTION_MANAGE} + platform
 * account). Commercial history is protected:
 * <ul>
 *   <li>A plan version is changed in place only while it is a DRAFT that no subscription references.
 *       Anything else gets a new DRAFT version (a copy) and the original row is left untouched, so every school
 *       keeps the exact version, price and entitlements it subscribed to.</li>
 *   <li>Status moves only DRAFT → ACTIVE (publish) and ACTIVE → DEPRECATED. Nothing is deleted.</li>
 *   <li>Publishing may also deprecate the older ACTIVE versions of the same plan (same transaction).</li>
 * </ul>
 * Every change is recorded in {@code audit_log} (entity type {@value #AUDIT_ENTITY}) in the same transaction,
 * with the signed-in user as the actor. Plans, features and schools are always loaded on the server.
 */
public interface PlatformPlanManagementService {

    String AUDIT_ENTITY = "SUBSCRIPTION_PLAN";

    // ------------------------------------------------------------------ read (pages)

    @PreAuthorize(PlanManagementAccess.MANAGE)
    Overview overview();

    @PreAuthorize(PlanManagementAccess.MANAGE)
    Page<PlanRow> plans(Criteria criteria, Pageable pageable);

    @PreAuthorize(PlanManagementAccess.MANAGE)
    Optional<PlanDetail> plan(UUID id);

    /** The whole feature catalogue grouped by module (inactive features are listed but cannot be added). */
    @PreAuthorize(PlanManagementAccess.MANAGE)
    List<CatalogGroup> featureCatalog();

    /** The school a custom plan would be made for, with its custom plans that are ACTIVE now. */
    @PreAuthorize(PlanManagementAccess.MANAGE)
    Optional<CustomPlanContext> customPlanContext(String schoolCode);

    /** Two to {@value PlanManagementViews#MAX_COMPARE} plan versions side by side. */
    @PreAuthorize(PlanManagementAccess.MANAGE)
    Comparison compare(List<UUID> planIds);

    // ------------------------------------------------------------------ manage (pages)

    /** Creates version 1 of a new plan code as a DRAFT; refused when the code already exists. Returns its id. */
    @PreAuthorize(PlanManagementAccess.MANAGE)
    UUID createPlan(String planCode, PlanTerms terms);

    /** Changes a DRAFT version that no subscription references; {@code expectedVersion} is its optimistic lock. */
    @PreAuthorize(PlanManagementAccess.MANAGE)
    void updateDraft(UUID planId, long expectedVersion, PlanTerms terms);

    /** Copies a version's terms and entitlements into the next DRAFT version of its code. Returns the new id. */
    @PreAuthorize(PlanManagementAccess.MANAGE)
    UUID createVersion(UUID sourcePlanId);

    /** DRAFT → ACTIVE; optionally deprecates the older ACTIVE versions of the code. Returns a summary. */
    @PreAuthorize(PlanManagementAccess.MANAGE)
    String publish(UUID planId, Long expectedVersion, boolean deprecateOlderActive);

    /** ACTIVE → DEPRECATED. Subscriptions keep the version. */
    @PreAuthorize(PlanManagementAccess.MANAGE)
    void deprecate(UUID planId, Long expectedVersion);

    /**
     * Creates and immediately publishes a custom plan for one school (existing behaviour); optionally deprecates
     * the school's other ACTIVE custom plans. Returns the new plan's id.
     */
    @PreAuthorize(PlanManagementAccess.MANAGE)
    UUID createCustomPlan(UUID schoolId, PlanTerms terms, boolean deprecateOlderActive);

    // ------------------------------------------------------------------ REST API (/api/v1/subscription-plans)

    @PreAuthorize(PlanManagementAccess.MANAGE)
    Page<SubscriptionPlanResponse> apiListPlans(PlanStatus status, Pageable pageable);

    @PreAuthorize(PlanManagementAccess.MANAGE)
    SubscriptionPlanResponse apiGetPlan(UUID id);

    @PreAuthorize(PlanManagementAccess.MANAGE)
    List<SubscriptionPlanResponse> apiPlansByTier(PlanTier tier);

    /** Existing semantics: a new code starts at version 1, an existing code gets its next DRAFT version. */
    @PreAuthorize(PlanManagementAccess.MANAGE)
    SubscriptionPlanResponse apiCreatePlan(CreateSubscriptionPlanRequest request);

    @PreAuthorize(PlanManagementAccess.MANAGE)
    SubscriptionPlanResponse apiPublish(UUID id, boolean deprecateOlderActive);

    @PreAuthorize(PlanManagementAccess.MANAGE)
    SubscriptionPlanResponse apiDeprecate(UUID id);

    @PreAuthorize(PlanManagementAccess.MANAGE)
    SubscriptionPlanResponse apiCreateCustomPlan(CustomSchoolPlanRequest request, boolean deprecateOlderActive);
}
