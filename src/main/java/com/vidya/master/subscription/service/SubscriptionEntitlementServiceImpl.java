package com.vidya.master.subscription.service;

import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.master.school.entity.School;
import com.vidya.master.school.repository.SchoolRepository;
import com.vidya.master.subscription.dto.CalculatePlanQuoteRequest;
import com.vidya.master.subscription.dto.CalculatePlanQuoteResponse;
import com.vidya.master.subscription.dto.ModuleFeatureGroupResponse;
import com.vidya.master.subscription.dto.ModuleFeatureItemResponse;
import com.vidya.master.subscription.dto.QuoteItemBreakdown;
import com.vidya.master.subscription.dto.SchoolEntitlementResponse;
import com.vidya.master.subscription.dto.SchoolFeatureOverrideRequest;
import com.vidya.master.subscription.dto.SchoolFeatureOverrideResponse;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.FeatureStatus;
import com.vidya.master.subscription.entity.PlanTier;
import com.vidya.master.subscription.entity.SchoolSubscription;
import com.vidya.master.subscription.entity.SchoolSubscriptionFeatureOverride;
import com.vidya.master.subscription.entity.SubscriptionFeature;
import com.vidya.master.subscription.entity.SubscriptionPlan;
import com.vidya.master.subscription.entity.SubscriptionPlanFeature;
import com.vidya.master.subscription.repository.SchoolSubscriptionFeatureOverrideRepository;
import com.vidya.master.subscription.repository.SchoolSubscriptionRepository;
import com.vidya.master.subscription.repository.SubscriptionFeatureRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
@Transactional(transactionManager = "masterTransactionManager")
public class SubscriptionEntitlementServiceImpl implements SubscriptionEntitlementService {

    private final SchoolRepository schoolRepository;
    private final SchoolSubscriptionRepository schoolSubscriptionRepository;
    private final SubscriptionFeatureRepository subscriptionFeatureRepository;
    private final SchoolSubscriptionFeatureOverrideRepository overrideRepository;

    /** Optional so unit tests can build the service without it; evicts cached permissions on override changes. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.ApplicationEventPublisher eventPublisher;

    /** Plan versions priced by the quote calculator. Field-injected so the constructor used by unit tests is unchanged. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.vidya.master.subscription.repository.SubscriptionPlanRepository planRepository;

    private void publishAccessChange(String reason) {
        if (eventPublisher != null) {
            eventPublisher.publishEvent(com.vidya.security.access.service.AccessChangedEvent.all(reason));
        }
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public SchoolEntitlementResponse getSchoolEntitlements(UUID schoolId) {
        School school = schoolRepository.findById(schoolId)
                .orElseThrow(() -> new ResourceNotFoundException("School", schoolId));

        List<SchoolSubscription> activeSubs = schoolSubscriptionRepository.findActiveSubscriptionsBySchoolId(schoolId);
        SchoolSubscription activeSub = activeSubs.isEmpty() ? null : activeSubs.get(0);
        SubscriptionPlan plan = activeSub != null ? activeSub.getPlan() : null;

        Map<String, SubscriptionPlanFeature> planFeatureMap = new HashMap<>();
        if (plan != null && plan.getFeatures() != null) {
            for (SubscriptionPlanFeature pf : plan.getFeatures()) {
                if (pf.getFeature() != null) {
                    planFeatureMap.put(pf.getFeature().getFeatureCode(), pf);
                }
            }
        }

        List<SchoolSubscriptionFeatureOverride> overrides = overrideRepository.findBySchoolId(schoolId);
        Map<String, SchoolSubscriptionFeatureOverride> overrideMap = overrides.stream()
                .collect(Collectors.toMap(SchoolSubscriptionFeatureOverride::getFeatureCode, o -> o, (a, b) -> a));

        List<SubscriptionFeature> allFeatures = subscriptionFeatureRepository.findAllByOrderByDisplayOrderAsc();

        // Group features by parent module
        Map<String, List<ModuleFeatureItemResponse>> moduleMap = new LinkedHashMap<>();
        for (SubscriptionFeature feat : allFeatures) {
            String parentModule = feat.getParentModuleCode() != null ? feat.getParentModuleCode() : feat.getCategory().name();

            boolean isEnabled = false;
            Integer limit = null;

            // Features are granted only while the school has a TRIAL or ACTIVE subscription: a SUSPENDED (or
            // unpaid, cancelled, expired or missing) subscription grants nothing, and an override cannot bypass that.
            if (activeSub == null) {
                isEnabled = false;
            } else if (overrideMap.containsKey(feat.getFeatureCode())) {
                SchoolSubscriptionFeatureOverride ovr = overrideMap.get(feat.getFeatureCode());
                isEnabled = ovr.isEnabled();
                limit = ovr.getCustomUsageLimit();
            } else if (planFeatureMap.containsKey(feat.getFeatureCode())) {
                SubscriptionPlanFeature pf = planFeatureMap.get(feat.getFeatureCode());
                isEnabled = pf.isIncluded();
                limit = pf.getUsageLimit();
            }
            // An INACTIVE catalogue feature is off for every school, whatever the plan or an override says.
            if (feat.getStatus() != FeatureStatus.ACTIVE) {
                isEnabled = false;
            }

            ModuleFeatureItemResponse item = new ModuleFeatureItemResponse(
                    feat.getId(),
                    feat.getFeatureCode(),
                    feat.getName(),
                    feat.getDescription(),
                    feat.getCategory(),
                    feat.getSubCategory(),
                    feat.getBasePrice(),
                    feat.isAddon(),
                    feat.getDisplayOrder(),
                    isEnabled,
                    limit
            );

            moduleMap.computeIfAbsent(parentModule, k -> new ArrayList<>()).add(item);
        }

        List<ModuleFeatureGroupResponse> moduleGroups = new ArrayList<>();
        for (Map.Entry<String, List<ModuleFeatureItemResponse>> entry : moduleMap.entrySet()) {
            String moduleCode = entry.getKey();
            List<ModuleFeatureItemResponse> items = entry.getValue();
            boolean isAnyEnabled = items.stream().anyMatch(ModuleFeatureItemResponse::isEnabled);
            BigDecimal modulePrice = items.stream()
                    .map(ModuleFeatureItemResponse::basePrice)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);

            moduleGroups.add(new ModuleFeatureGroupResponse(
                    moduleCode,
                    formatModuleName(moduleCode),
                    "Module bundle for " + formatModuleName(moduleCode),
                    modulePrice,
                    isAnyEnabled,
                    items
            ));
        }

        List<SchoolFeatureOverrideResponse> overrideResponses = overrides.stream()
                .map(this::toOverrideResponse)
                .toList();

        return new SchoolEntitlementResponse(
                schoolId,
                activeSub != null ? activeSub.getId() : null,
                plan != null ? plan.getPlanCode() : "NO_ACTIVE_PLAN",
                plan != null ? plan.getName() : "No Active Subscription",
                plan != null ? plan.getTier() : PlanTier.CUSTOM,
                plan != null && plan.isCustom(),
                moduleGroups,
                overrideResponses
        );
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public boolean isFeatureEnabled(UUID schoolId, String featureCode) {
        // An INACTIVE (or unknown) catalogue feature is off for every school, whatever the plan or an override says.
        Optional<SubscriptionFeature> catalogFeature = subscriptionFeatureRepository.findByFeatureCode(featureCode.trim().toUpperCase());
        if (catalogFeature.isEmpty() || catalogFeature.get().getStatus() != FeatureStatus.ACTIVE) {
            return false;
        }
        // Only a TRIAL or ACTIVE subscription grants features; overrides refine it and never replace it (a
        // SUSPENDED subscription grants nothing, whatever the school's overrides say).
        List<SchoolSubscription> activeSubs = schoolSubscriptionRepository.findActiveSubscriptionsBySchoolId(schoolId);
        if (activeSubs.isEmpty()) {
            return false;
        }
        Optional<SchoolSubscriptionFeatureOverride> override =
                overrideRepository.findBySchoolIdAndFeatureCode(schoolId, featureCode.trim().toUpperCase());
        if (override.isPresent()) {
            return override.get().isEnabled();
        }

        SubscriptionPlan plan = activeSubs.get(0).getPlan();
        if (plan == null || plan.getFeatures() == null) {
            return false;
        }

        return plan.getFeatures().stream()
                .filter(pf -> pf.getFeature() != null && pf.getFeature().getFeatureCode().equalsIgnoreCase(featureCode))
                .findFirst()
                .map(SubscriptionPlanFeature::isIncluded)
                .orElse(false);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public java.util.Set<String> getEnabledFeatureCodes(UUID schoolId) {
        if (schoolId == null) {
            return java.util.Set.of();
        }
        java.util.Set<String> enabled = new java.util.HashSet<>();

        List<SchoolSubscription> activeSubs = schoolSubscriptionRepository.findActiveSubscriptionsBySchoolId(schoolId);
        if (activeSubs.isEmpty()) {
            // No TRIAL or ACTIVE subscription (e.g. SUSPENDED): nothing is granted, overrides included.
            return java.util.Set.of();
        }
        if (activeSubs.get(0).getPlan() != null && activeSubs.get(0).getPlan().getFeatures() != null) {
            for (SubscriptionPlanFeature pf : activeSubs.get(0).getPlan().getFeatures()) {
                if (pf.isIncluded() && pf.getFeature() != null) {
                    enabled.add(pf.getFeature().getFeatureCode().toUpperCase());
                }
            }
        }

        for (SchoolSubscriptionFeatureOverride override : overrideRepository.findBySchoolId(schoolId)) {
            String code = override.getFeatureCode().toUpperCase();
            if (override.isEnabled()) {
                enabled.add(code);
            } else {
                enabled.remove(code);
            }
        }

        // Only features that are live in the catalog count; INACTIVE is a platform-wide kill switch.
        java.util.Set<String> result = new java.util.HashSet<>();
        for (SubscriptionFeature feature : subscriptionFeatureRepository.findByStatus(FeatureStatus.ACTIVE)) {
            String code = feature.getFeatureCode().toUpperCase();
            if (enabled.contains(code)) {
                result.add(code);
                if (feature.getParentModuleCode() != null) {
                    result.add(feature.getParentModuleCode().toUpperCase());
                }
            }
        }
        return java.util.Collections.unmodifiableSet(result);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public boolean isModuleEnabled(UUID schoolId, String moduleCode) {
        List<SubscriptionFeature> moduleFeatures = subscriptionFeatureRepository.findByParentModuleCode(moduleCode.trim().toUpperCase());
        if (moduleFeatures.isEmpty()) {
            // Check as direct feature
            return isFeatureEnabled(schoolId, moduleCode);
        }
        return moduleFeatures.stream().anyMatch(f -> isFeatureEnabled(schoolId, f.getFeatureCode()));
    }

    @Override
    public SchoolFeatureOverrideResponse overrideSchoolFeature(UUID schoolId, SchoolFeatureOverrideRequest request, UUID platformUserId) {
        School school = schoolRepository.findById(schoolId)
                .orElseThrow(() -> new ResourceNotFoundException("School", schoolId));

        String code = request.featureCode().trim().toUpperCase();
        SubscriptionFeature feature = subscriptionFeatureRepository.findByFeatureCode(code)
                .orElseThrow(() -> new ResourceNotFoundException("SubscriptionFeature", code));
        if (request.isEnabled() && feature.getStatus() != FeatureStatus.ACTIVE) {
            throw new com.vidya.common.exception.BusinessException("FEATURE_OVERRIDE",
                    code + " is inactive in the catalogue; an override cannot enable it.");
        }
        if (request.customUsageLimit() != null && request.customUsageLimit() < 1) {
            throw new com.vidya.common.exception.BusinessException("FEATURE_OVERRIDE", "A usage limit must be at least 1.");
        }
        if (request.addonPrice() != null && request.addonPrice().signum() < 0) {
            throw new com.vidya.common.exception.BusinessException("FEATURE_OVERRIDE", "The add-on price cannot be negative.");
        }

        List<SchoolSubscription> activeSubs = schoolSubscriptionRepository.findActiveSubscriptionsBySchoolId(schoolId);
        SchoolSubscription activeSub = activeSubs.isEmpty() ? null : activeSubs.get(0);

        SchoolSubscriptionFeatureOverride override = overrideRepository.findBySchoolIdAndFeatureCode(schoolId, code)
                .orElseGet(() -> new SchoolSubscriptionFeatureOverride(
                        school, activeSub, code, request.isEnabled(),
                        request.customUsageLimit(), request.addonPrice(), request.notes(), platformUserId));

        override.setEnabled(request.isEnabled());
        override.setCustomUsageLimit(request.customUsageLimit());
        if (request.addonPrice() != null) {
            override.setAddonPrice(request.addonPrice());
        }
        override.setNotes(request.notes());
        override.setOverriddenBy(platformUserId);

        SchoolSubscriptionFeatureOverride saved = overrideRepository.save(override);
        log.info("Overrode feature [{}] for school [{}] to enabled=[{}]", code, schoolId, saved.isEnabled());
        publishAccessChange("Feature override " + code + " for school " + schoolId);
        return toOverrideResponse(saved);
    }

    @Override
    public void removeSchoolFeatureOverride(UUID schoolId, String featureCode) {
        overrideRepository.deleteBySchoolIdAndFeatureCode(schoolId, featureCode.trim().toUpperCase());
        log.info("Reset feature override [{}] for school [{}] to plan defaults", featureCode, schoolId);
        publishAccessChange("Feature override reset " + featureCode + " for school " + schoolId);
    }

    /**
     * Prices a plan version with {@link SubscriptionPricing}, the calculation subscription creation uses, so the quote
     * equals the subscription. A tier alone has no price: {@code planId} is required. Only ACTIVE standard plans in
     * effect are quoted here; custom plans are quoted for platform users on the subscription pages.
     */
    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public CalculatePlanQuoteResponse calculatePlanQuote(CalculatePlanQuoteRequest request) {
        if (request.planId() == null) {
            throw new com.vidya.common.exception.BusinessException("QUOTE_PLAN_REQUIRED",
                    "planId is required: quotes are priced from a published plan version, and a tier alone has no price.");
        }
        // A subscription cannot carry purchased add-ons yet, so a quote must not contain any (it would not match).
        if (request.selectedFeatureCodes() != null && request.selectedFeatureCodes().stream().anyMatch(c -> c != null && !c.isBlank())) {
            throw new com.vidya.common.exception.BusinessException("ADDONS_NOT_SUPPORTED",
                    "Add-ons cannot be quoted: subscriptions cannot record purchased add-ons yet, so the quote would not match "
                            + "the subscription. Remove selectedFeatureCodes.");
        }
        if (request.discountPercentage() != null && request.discountPercentage().signum() != 0) {
            throw new com.vidya.common.exception.BusinessException("SUBSCRIPTION_PRICING",
                    "Percentage discounts are not supported; send discountAmount with discountReason.");
        }
        SubscriptionPlan plan = planRepository == null ? null : planRepository.findById(request.planId()).orElse(null);
        if (plan == null) {
            throw new ResourceNotFoundException("SubscriptionPlan", request.planId());
        }
        if (plan.isCustom()) {
            throw new com.vidya.common.exception.BusinessException("SUBSCRIPTION_ELIGIBILITY",
                    "Custom plans are quoted on the platform subscription pages.");
        }
        SubscriptionRules.requireSubscribable(plan, null, request.billingCycle(), java.time.LocalDate.now());
        SubscriptionPricing.Quote quote = SubscriptionPricing.price(plan, request.discountAmount(), request.discountReason());
        return toQuoteResponse(plan, quote);
    }

    /** The quote response (unchanged structure) for a priced plan version. */
    public static CalculatePlanQuoteResponse toQuoteResponse(SubscriptionPlan plan, SubscriptionPricing.Quote quote) {
        return new CalculatePlanQuoteResponse(
                plan.getTier(),
                quote.cycle(),
                quote.planPrice(),
                quote.addonsTotal(),
                quote.subtotal(),
                quote.discount(),
                quote.taxable(),
                quote.taxRatePercent(),
                quote.tax(),
                quote.total(),
                quote.lines().stream().map(l -> new QuoteItemBreakdown(l.code(), l.name(), l.kind(), l.amount(), l.rule())).toList());
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public List<ModuleFeatureGroupResponse> getModularFeatureCatalog() {
        List<SubscriptionFeature> allFeatures = subscriptionFeatureRepository.findAllByOrderByDisplayOrderAsc();

        Map<String, List<ModuleFeatureItemResponse>> moduleMap = new LinkedHashMap<>();
        for (SubscriptionFeature feat : allFeatures) {
            String parentModule = feat.getParentModuleCode() != null ? feat.getParentModuleCode() : feat.getCategory().name();

            ModuleFeatureItemResponse item = new ModuleFeatureItemResponse(
                    feat.getId(),
                    feat.getFeatureCode(),
                    feat.getName(),
                    feat.getDescription(),
                    feat.getCategory(),
                    feat.getSubCategory(),
                    feat.getBasePrice(),
                    feat.isAddon(),
                    feat.getDisplayOrder(),
                    feat.getStatus() == FeatureStatus.ACTIVE,
                    null
            );

            moduleMap.computeIfAbsent(parentModule, k -> new ArrayList<>()).add(item);
        }

        List<ModuleFeatureGroupResponse> groups = new ArrayList<>();
        for (Map.Entry<String, List<ModuleFeatureItemResponse>> entry : moduleMap.entrySet()) {
            String moduleCode = entry.getKey();
            List<ModuleFeatureItemResponse> items = entry.getValue();
            BigDecimal modulePrice = items.stream()
                    .map(ModuleFeatureItemResponse::basePrice)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);

            groups.add(new ModuleFeatureGroupResponse(
                    moduleCode,
                    formatModuleName(moduleCode),
                    "Complete modular suite for " + formatModuleName(moduleCode),
                    modulePrice,
                    true,
                    items
            ));
        }
        return groups;
    }

    private SchoolFeatureOverrideResponse toOverrideResponse(SchoolSubscriptionFeatureOverride ovr) {
        Optional<SubscriptionFeature> featOpt = subscriptionFeatureRepository.findByFeatureCode(ovr.getFeatureCode());
        String name = featOpt.map(SubscriptionFeature::getName).orElse(ovr.getFeatureCode());
        String module = featOpt.map(SubscriptionFeature::getParentModuleCode).orElse(null);
        String subCat = featOpt.map(SubscriptionFeature::getSubCategory).orElse(null);

        return new SchoolFeatureOverrideResponse(
                ovr.getId(),
                ovr.getSchool().getId(),
                ovr.getFeatureCode(),
                name,
                module,
                subCat,
                ovr.isEnabled(),
                ovr.getCustomUsageLimit(),
                ovr.getAddonPrice(),
                ovr.getNotes(),
                ovr.getOverriddenBy(),
                ovr.getUpdatedAt()
        );
    }

    private String formatModuleName(String moduleCode) {
        String[] parts = moduleCode.toLowerCase().split("_");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (!part.isEmpty()) {
                sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1)).append(" ");
            }
        }
        return sb.toString().trim();
    }
}
