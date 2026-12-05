package com.vidya.master.subscription.controller;

import com.vidya.master.subscription.management.PlanManagementAccess;

import com.vidya.common.api.ApiResponse;
import com.vidya.common.api.ApiResponseCode;
import com.vidya.common.api.PagedApiResponse;
import com.vidya.master.subscription.dto.CreateSubscriptionPlanRequest;
import com.vidya.master.subscription.dto.SubscriptionFeatureResponse;
import com.vidya.master.subscription.dto.SubscriptionPlanResponse;
import com.vidya.master.subscription.dto.CalculatePlanQuoteRequest;
import com.vidya.master.subscription.dto.CalculatePlanQuoteResponse;
import com.vidya.master.subscription.dto.CustomSchoolPlanRequest;
import com.vidya.master.subscription.dto.ModuleFeatureGroupResponse;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.PlanTier;
import com.vidya.master.subscription.service.SubscriptionEntitlementService;
import com.vidya.master.subscription.service.SubscriptionPlanService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * REST Controller for subscription plan catalog and feature management.
 *
 * <p>The public catalogue, by-code, feature, module, tier-list and quote endpoints are unchanged. Listing all plans,
 * reading a plan by id, listing by tier and every change are platform operations
 * ({@link PlanManagementAccess#MANAGE}) served by {@code PlatformPlanManagementService}, which validates, keeps
 * published versions unchanged and audits every change. Publishing and custom plans accept an optional
 * {@code deprecateOlderActive} flag (default false, the previous behaviour).
 */
@RestController
@RequestMapping("/api/v1/subscription-plans")
@RequiredArgsConstructor
public class SubscriptionPlanController {

    private final SubscriptionPlanService subscriptionPlanService;
    private final SubscriptionEntitlementService entitlementService;
    private final com.vidya.master.subscription.management.PlatformPlanManagementService planManagement;

    @GetMapping("/tiers")
    public ResponseEntity<ApiResponse<List<PlanTier>>> getAvailableTiers() {
        List<PlanTier> tiers = subscriptionPlanService.getAvailableTiers();
        return ResponseEntity.ok(ApiResponse.success(
                ApiResponseCode.TIERS_FOUND,
                "Available plan tiers retrieved successfully",
                tiers
        ));
    }

    @PreAuthorize(PlanManagementAccess.MANAGE)
    @GetMapping("/tier/{tier}")
    public ResponseEntity<ApiResponse<List<SubscriptionPlanResponse>>> getPlansByTier(@PathVariable PlanTier tier) {
        List<SubscriptionPlanResponse> plans = planManagement.apiPlansByTier(tier);
        return ResponseEntity.ok(ApiResponse.success(
                ApiResponseCode.PLANS_FOUND,
                "Plans for tier " + tier + " retrieved successfully",
                plans
        ));
    }

    @GetMapping("/modules")
    public ResponseEntity<ApiResponse<List<ModuleFeatureGroupResponse>>> getModularCatalog() {
        List<ModuleFeatureGroupResponse> catalog = entitlementService.getModularFeatureCatalog();
        return ResponseEntity.ok(ApiResponse.success(
                ApiResponseCode.MODULES_FOUND,
                "Modular and sub-feature catalog retrieved successfully",
                catalog
        ));
    }

    @PostMapping("/calculate-quote")
    public ResponseEntity<ApiResponse<CalculatePlanQuoteResponse>> calculateQuote(
            @Valid @RequestBody CalculatePlanQuoteRequest request) {
        CalculatePlanQuoteResponse quote = entitlementService.calculatePlanQuote(request);
        return ResponseEntity.ok(ApiResponse.success(
                ApiResponseCode.QUOTE_CALCULATED,
                "Subscription plan quote calculated successfully",
                quote
        ));
    }

    @PreAuthorize(PlanManagementAccess.MANAGE)
    @PostMapping("/custom-plan")
    public ResponseEntity<ApiResponse<SubscriptionPlanResponse>> createCustomSchoolPlan(
            @Valid @RequestBody CustomSchoolPlanRequest request,
            @RequestParam(name = "deprecateOlderActive", defaultValue = "false") boolean deprecateOlderActive) {
        SubscriptionPlanResponse plan = planManagement.apiCreateCustomPlan(request, deprecateOlderActive);
        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(ApiResponse.success(
                        ApiResponseCode.PLAN_CREATED,
                        "Custom school plan created and published successfully",
                        plan
                ));
    }

    @GetMapping("/catalog")
    public ResponseEntity<ApiResponse<List<SubscriptionPlanResponse>>> getPublicCatalog() {
        List<SubscriptionPlanResponse> plans = subscriptionPlanService.getActivePublicPlans();
        return ResponseEntity.ok(ApiResponse.success(
                ApiResponseCode.PLANS_FOUND,
                "Public plan catalog retrieved successfully",
                plans
        ));
    }

    @GetMapping("/features")
    public ResponseEntity<ApiResponse<List<SubscriptionFeatureResponse>>> getAllFeatures() {
        List<SubscriptionFeatureResponse> features = subscriptionPlanService.getAllFeatures();
        return ResponseEntity.ok(ApiResponse.success(
                ApiResponseCode.FEATURES_FOUND,
                "Feature catalog retrieved successfully",
                features
        ));
    }

    @PreAuthorize(PlanManagementAccess.MANAGE)
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<SubscriptionPlanResponse>> getPlanById(@PathVariable UUID id) {
        SubscriptionPlanResponse response = planManagement.apiGetPlan(id);
        return ResponseEntity.ok(ApiResponse.success(
                ApiResponseCode.PLAN_FOUND,
                "Subscription plan retrieved successfully",
                response
        ));
    }

    @GetMapping("/code/{planCode}")
    public ResponseEntity<ApiResponse<SubscriptionPlanResponse>> getActivePlanByCode(@PathVariable String planCode) {
        SubscriptionPlanResponse response = subscriptionPlanService.getActivePlanByCode(planCode);
        return ResponseEntity.ok(ApiResponse.success(
                ApiResponseCode.PLAN_FOUND,
                "Active subscription plan retrieved successfully",
                response
        ));
    }

    @PreAuthorize(PlanManagementAccess.MANAGE)
    @GetMapping
    public ResponseEntity<PagedApiResponse<SubscriptionPlanResponse>> getAllPlans(
            @RequestParam(required = false) PlanStatus status,
            @PageableDefault(size = 20) Pageable pageable) {
        Page<SubscriptionPlanResponse> page = planManagement.apiListPlans(status, pageable);
        return ResponseEntity.ok(PagedApiResponse.of(
                ApiResponseCode.PLANS_FOUND,
                "Subscription plans retrieved successfully",
                page.getContent(),
                page
        ));
    }

    @PreAuthorize(PlanManagementAccess.MANAGE)
    @PostMapping
    public ResponseEntity<ApiResponse<SubscriptionPlanResponse>> createPlan(
            @Valid @RequestBody CreateSubscriptionPlanRequest request) {
        SubscriptionPlanResponse response = planManagement.apiCreatePlan(request);
        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(ApiResponse.success(
                        ApiResponseCode.PLAN_CREATED,
                        "Subscription plan created successfully",
                        response
                ));
    }

    @PreAuthorize(PlanManagementAccess.MANAGE)
    @PatchMapping("/{id}/publish")
    public ResponseEntity<ApiResponse<SubscriptionPlanResponse>> publishPlan(@PathVariable UUID id,
            @RequestParam(name = "deprecateOlderActive", defaultValue = "false") boolean deprecateOlderActive) {
        SubscriptionPlanResponse response = planManagement.apiPublish(id, deprecateOlderActive);
        return ResponseEntity.ok(ApiResponse.success(
                ApiResponseCode.PLAN_UPDATED,
                "Subscription plan published successfully",
                response
        ));
    }

    @PreAuthorize(PlanManagementAccess.MANAGE)
    @PatchMapping("/{id}/deprecate")
    public ResponseEntity<ApiResponse<SubscriptionPlanResponse>> deprecatePlan(@PathVariable UUID id) {
        SubscriptionPlanResponse response = planManagement.apiDeprecate(id);
        return ResponseEntity.ok(ApiResponse.success(
                ApiResponseCode.PLAN_UPDATED,
                "Subscription plan deprecated successfully",
                response
        ));
    }
}
