package com.vidya.master.subscription.controller;

import com.vidya.common.api.ApiResponse;
import com.vidya.common.api.ApiResponseCode;
import com.vidya.common.api.PagedApiResponse;
import com.vidya.master.subscription.dto.SchoolSubscriptionResponse;
import com.vidya.master.subscription.dto.SubscribeSchoolRequest;
import com.vidya.master.subscription.service.SchoolSubscriptionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.vidya.master.subscription.dto.SchoolEntitlementResponse;
import com.vidya.master.subscription.dto.SchoolFeatureOverrideRequest;
import com.vidya.master.subscription.dto.SchoolFeatureOverrideResponse;
import com.vidya.master.subscription.service.SubscriptionEntitlementService;
import com.vidya.master.subscription.management.PlatformSubscriptionManagementService;
import com.vidya.master.subscription.management.SubscriptionManagementAccess;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PutMapping;

import java.util.UUID;

/**
 * REST Controller for managing school-level subscriptions.
 *
 * <p>Reads ({@code SUBSCRIPTION_READ} + access to the school) are unchanged: a school's own staff still see their
 * subscription, entitlements and history. Every change goes through {@link PlatformSubscriptionManagementService} and
 * needs {@code SUBSCRIPTION_MANAGE} on a platform account (Step 3.8); a subscription is changed only through its own
 * school's URL. Response formats are unchanged; refused changes answer with the usual error body (403, 404, 422).
 */
@RestController
@RequestMapping("/api/v1/schools/{schoolId}/subscriptions")
@RequiredArgsConstructor
public class SchoolSubscriptionController {

    private final SchoolSubscriptionService schoolSubscriptionService;
    private final SubscriptionEntitlementService entitlementService;
    private final PlatformSubscriptionManagementService subscriptionManagement;

    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    @PostMapping
    public ResponseEntity<ApiResponse<SchoolSubscriptionResponse>> subscribeSchool(
            @PathVariable UUID schoolId,
            @Valid @RequestBody SubscribeSchoolRequest request) {

        // The school always comes from the path, never from the body.
        SchoolSubscriptionResponse response = subscriptionManagement.apiSubscribe(schoolId, request);
        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(ApiResponse.success(
                        ApiResponseCode.SUBSCRIPTION_CREATED,
                        "School subscribed to plan successfully",
                        response
                ));
    }

    @PreAuthorize("hasAuthority('SUBSCRIPTION_READ') and @tenantAuthorizationService.canAccessSchool(authentication, #schoolId)")
    @GetMapping("/active")
    public ResponseEntity<ApiResponse<SchoolSubscriptionResponse>> getActiveSubscription(
            @PathVariable UUID schoolId) {
        SchoolSubscriptionResponse response = schoolSubscriptionService.getActiveSubscriptionForSchool(schoolId);
        return ResponseEntity.ok(ApiResponse.success(
                ApiResponseCode.SUBSCRIPTION_FOUND,
                "Active subscription retrieved successfully",
                response
        ));
    }

    @PreAuthorize("hasAuthority('SUBSCRIPTION_READ') and @tenantAuthorizationService.canAccessSchool(authentication, #schoolId)")
    @GetMapping("/entitlements")
    public ResponseEntity<ApiResponse<SchoolEntitlementResponse>> getSchoolEntitlements(
            @PathVariable UUID schoolId) {
        SchoolEntitlementResponse response = entitlementService.getSchoolEntitlements(schoolId);
        return ResponseEntity.ok(ApiResponse.success(
                ApiResponseCode.ENTITLEMENTS_FOUND,
                "School modular entitlements tree retrieved successfully",
                response
        ));
    }

    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    @PutMapping("/feature-overrides")
    public ResponseEntity<ApiResponse<SchoolFeatureOverrideResponse>> overrideFeature(
            @PathVariable UUID schoolId,
            @Valid @RequestBody SchoolFeatureOverrideRequest request) {
        // The actor (overridden_by and the audit row) is the signed-in user, taken by the service.
        SchoolFeatureOverrideResponse response = subscriptionManagement.apiOverride(schoolId, request);
        return ResponseEntity.ok(ApiResponse.success(
                ApiResponseCode.FEATURE_OVERRIDDEN,
                "Feature override applied successfully for school",
                response
        ));
    }

    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    @DeleteMapping("/feature-overrides/{featureCode}")
    public ResponseEntity<ApiResponse<Void>> removeFeatureOverride(
            @PathVariable UUID schoolId,
            @PathVariable String featureCode) {
        subscriptionManagement.apiRemoveOverride(schoolId, featureCode);
        return ResponseEntity.ok(ApiResponse.success(
                ApiResponseCode.FEATURE_OVERRIDE_REMOVED,
                "Feature override removed and restored to plan defaults",
                null
        ));
    }

    @PreAuthorize("hasAuthority('SUBSCRIPTION_READ') and @tenantAuthorizationService.canAccessSchool(authentication, #schoolId)")
    @GetMapping
    public ResponseEntity<PagedApiResponse<SchoolSubscriptionResponse>> getSubscriptionHistory(
            @PathVariable UUID schoolId,
            @PageableDefault(size = 20) Pageable pageable) {
        Page<SchoolSubscriptionResponse> page = schoolSubscriptionService.getSubscriptionHistory(schoolId, pageable);
        return ResponseEntity.ok(PagedApiResponse.of(
                ApiResponseCode.SUBSCRIPTION_FOUND,
                "Subscription history retrieved successfully",
                page.getContent(),
                page
        ));
    }

    @PreAuthorize(SubscriptionManagementAccess.MANAGE)
    @PostMapping("/{subscriptionId}/cancel")
    public ResponseEntity<ApiResponse<SchoolSubscriptionResponse>> cancelSubscription(
            @PathVariable UUID schoolId,
            @PathVariable UUID subscriptionId) {
        // A subscription of another school is answered as not found.
        SchoolSubscriptionResponse response = subscriptionManagement.apiCancel(schoolId, subscriptionId);
        return ResponseEntity.ok(ApiResponse.success(
                ApiResponseCode.SUBSCRIPTION_FOUND,
                "Subscription cancelled successfully",
                response
        ));
    }
}
