package com.vidya.master.subscription.management;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.master.audit.entity.AuditLog;
import com.vidya.master.audit.repository.AuditLogRepository;
import com.vidya.master.audit.service.AdminAuditService;
import com.vidya.master.school.entity.School;
import com.vidya.master.school.repository.SchoolRepository;
import com.vidya.master.subscription.dto.CreateSubscriptionPlanRequest;
import com.vidya.master.subscription.dto.CustomSchoolPlanRequest;
import com.vidya.master.subscription.dto.PlanFeatureRequest;
import com.vidya.master.subscription.dto.SubscriptionPlanResponse;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.FeatureStatus;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.PlanTier;
import com.vidya.master.subscription.entity.SchoolSubscription;
import com.vidya.master.subscription.entity.SubscriptionFeature;
import com.vidya.master.subscription.entity.SubscriptionPlan;
import com.vidya.master.subscription.entity.SubscriptionPlanFeature;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.master.subscription.management.PlanManagementViews.CatalogGroup;
import com.vidya.master.subscription.management.PlanManagementViews.CompareCell;
import com.vidya.master.subscription.management.PlanManagementViews.CompareRow;
import com.vidya.master.subscription.management.PlanManagementViews.Comparison;
import com.vidya.master.subscription.management.PlanManagementViews.Criteria;
import com.vidya.master.subscription.management.PlanManagementViews.CustomPlanContext;
import com.vidya.master.subscription.management.PlanManagementViews.EntitlementCommand;
import com.vidya.master.subscription.management.PlanManagementViews.Entitlement;
import com.vidya.master.subscription.management.PlanManagementViews.FeatureOption;
import com.vidya.master.subscription.management.PlanManagementViews.ModuleGroup;
import com.vidya.master.subscription.management.PlanManagementViews.Overview;
import com.vidya.master.subscription.management.PlanManagementViews.PlanDetail;
import com.vidya.master.subscription.management.PlanManagementViews.PlanRow;
import com.vidya.master.subscription.management.PlanManagementViews.PlanTerms;
import com.vidya.master.subscription.management.PlanManagementViews.SchoolRef;
import com.vidya.master.subscription.management.PlanManagementViews.SubscriptionRow;
import com.vidya.master.subscription.management.PlanManagementViews.VersionRow;
import com.vidya.master.subscription.mapper.SubscriptionMapper;
import com.vidya.master.subscription.repository.SchoolSubscriptionRepository;
import com.vidya.master.subscription.repository.SubscriptionFeatureRepository;
import com.vidya.master.subscription.repository.SubscriptionPlanFeatureRepository;
import com.vidya.master.subscription.repository.SubscriptionPlanRepository;
import com.vidya.master.subscription.service.SubscriptionPlanService;
import com.vidya.security.accessmanagement.AccessManagementViews.AuditEntry;
import com.vidya.security.repository.PlatformUserRepository;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * See {@link PlatformPlanManagementService}. Creation, publishing, deprecation and custom plans reuse
 * {@link SubscriptionPlanService} (versioning and the custom-plan rules stay there); this service adds the
 * platform validation, the history-preserving edit rules, the optional deprecation of superseded versions, the
 * read models and the audit trail.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(transactionManager = "masterTransactionManager")
public class PlatformPlanManagementServiceImpl implements PlatformPlanManagementService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    private static final Pattern PLAN_CODE = Pattern.compile("^[A-Z0-9][A-Z0-9_-]{0,49}$");
    /** numeric(12, 2): ten digits before the decimal point. */
    private static final BigDecimal MAX_PRICE = new BigDecimal("9999999999.99");
    private static final int SUBSCRIPTIONS_SHOWN = 20;
    private static final int HISTORY = 30;
    private static final String GENERAL_MODULE = "GENERAL";
    private static final Set<String> AUDIT_KEYS = Set.of("code", "version", "name", "description", "status",
            "billingCycle", "basePrice", "currency", "trialDays", "tier", "custom", "targetSchool", "effectiveFrom",
            "effectiveTo", "features", "featuresAdded", "featuresRemoved", "limitsChanged", "copiedFrom",
            "supersededBy", "olderVersionsDeprecated");

    private final SubscriptionPlanRepository planRepository;
    private final SubscriptionPlanFeatureRepository planFeatureRepository;
    private final SubscriptionFeatureRepository featureRepository;
    private final SchoolSubscriptionRepository subscriptionRepository;
    private final SchoolRepository schoolRepository;
    private final PlatformUserRepository userRepository;
    private final AuditLogRepository auditLogRepository;
    private final SubscriptionPlanService planService;
    private final SubscriptionMapper mapper;
    private final AdminAuditService audit;
    private final ObjectMapper objectMapper;

    // ====================================================================== read (pages)

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Overview overview() {
        Map<PlanStatus, Long> counts = new EnumMap<>(PlanStatus.class);
        for (Object[] row : planRepository.countGroupedByStatus()) {
            counts.put((PlanStatus) row[0], ((Number) row[1]).longValue());
        }
        return new Overview(counts);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Page<PlanRow> plans(Criteria criteria, Pageable pageable) {
        Page<SubscriptionPlan> page = planRepository.findAll(search(criteria), pageable);
        return new PageImpl<>(rows(page.getContent()), pageable, page.getTotalElements());
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Optional<PlanDetail> plan(UUID id) {
        List<SubscriptionPlan> found = planRepository.findWithFeaturesByIdIn(List.of(id));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        SubscriptionPlan p = found.get(0);
        List<SubscriptionPlan> versions = planRepository.findByPlanCodeOrderByVersionDesc(p.getPlanCode());
        Map<UUID, Map<SubscriptionStatus, Long>> usage = usage(versions.stream().map(SubscriptionPlan::getId).toList());
        Map<SubscriptionStatus, Long> mine = new EnumMap<>(SubscriptionStatus.class);
        mine.putAll(usage.getOrDefault(p.getId(), Map.of()));
        long subscriptionCount = total(mine);

        List<SchoolSubscription> subs = subscriptionCount == 0 ? List.of()
                : subscriptionRepository.findByPlan_Id(p.getId(),
                        PageRequest.of(0, SUBSCRIPTIONS_SHOWN, Sort.by(Sort.Direction.DESC, "createdAt"))).getContent();
        Set<UUID> schoolIds = subs.stream().map(SchoolSubscription::getSchoolId).collect(Collectors.toCollection(HashSet::new));
        if (p.getTargetSchoolId() != null) {
            schoolIds.add(p.getTargetSchoolId());
        }
        Map<UUID, School> schools = schools(schoolIds);
        List<SubscriptionRow> subscriptionRows = subs.stream().map(s -> {
            School school = schools.get(s.getSchoolId());
            return new SubscriptionRow(s.getSubscriptionCode(), school == null ? null : school.getSchoolCode(),
                    school == null ? "Unknown school" : school.getSchoolName(), s.getStatus(), s.getStartDate(),
                    s.getEndDate(), s.getFinalAmount(), s.getCurrency());
        }).toList();

        List<VersionRow> versionRows = versions.stream().map(v -> versionRow(v, usage)).toList();
        List<VersionRow> olderActive = olderActive(p, versions).stream().map(v -> versionRow(v, usage)).toList();
        VersionRow openDraft = versions.stream()
                .filter(v -> v.getStatus() == PlanStatus.DRAFT && !v.getId().equals(p.getId()) && sameFamily(v, p))
                .findFirst().map(v -> versionRow(v, usage)).orElse(null);

        String restriction = null;
        if (p.getStatus() != PlanStatus.DRAFT) {
            restriction = "Published plan versions are never changed, so every school keeps the terms it subscribed to. "
                    + "Create a new version to change the price or entitlements.";
        } else if (subscriptionCount > 0) {
            restriction = subscriptionCount + " subscription(s) already use this draft, so its terms are kept as they are. "
                    + "Create a new version to change them.";
        }

        List<AuditLog> historyRows = auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(
                AUDIT_ENTITY, p.getId(), PageRequest.of(0, HISTORY)).getContent();
        Set<UUID> actorIds = new HashSet<>();
        if (p.getCreatedBy() != null) {
            actorIds.add(p.getCreatedBy());
        }
        if (p.getUpdatedBy() != null) {
            actorIds.add(p.getUpdatedBy());
        }
        historyRows.stream().map(AuditLog::getPerformedBy).filter(Objects::nonNull).forEach(actorIds::add);
        Map<UUID, String> names = names(actorIds);

        List<ModuleGroup> modules = modules(p.getFeatures());
        int included = (int) p.getFeatures().stream().filter(SubscriptionPlanFeature::isIncluded).count();
        School target = p.getTargetSchoolId() == null ? null : schools.get(p.getTargetSchoolId());
        SchoolRef targetRef = p.getTargetSchoolId() == null ? null
                : new SchoolRef(p.getTargetSchoolId(), target == null ? null : target.getSchoolCode(),
                target == null ? "School no longer available" : target.getSchoolName());

        return Optional.of(new PlanDetail(p.getId(), p.getPlanCode(), p.getVersion(), p.getName(), p.getDescription(),
                p.getStatus(), p.getBillingCycle(), p.getBasePrice(), p.getCurrency(), p.getTrialDays(), p.getTier(),
                p.isCustom(), targetRef, p.getEffectiveFrom(), p.getEffectiveTo(), p.getVersionLock(), p.getCreatedAt(),
                p.getCreatedBy() == null ? null : names.get(p.getCreatedBy()), p.getUpdatedAt(),
                p.getUpdatedBy() == null ? null : names.get(p.getUpdatedBy()), modules, included, mine,
                subscriptionCount, subscriptionRows, versionRows, olderActive, openDraft, restriction,
                history(historyRows, names)));
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public List<CatalogGroup> featureCatalog() {
        Map<String, List<FeatureOption>> groups = new LinkedHashMap<>();
        for (SubscriptionFeature f : featureRepository.findAllByOrderByDisplayOrderAsc()) {
            groups.computeIfAbsent(module(f), k -> new ArrayList<>()).add(new FeatureOption(f.getId(), f.getFeatureCode(),
                    f.getName(), f.getDescription(), f.getCategory(), f.getStatus() == FeatureStatus.ACTIVE));
        }
        return groups.entrySet().stream().map(e -> new CatalogGroup(e.getKey(), List.copyOf(e.getValue()))).toList();
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Optional<CustomPlanContext> customPlanContext(String schoolCode) {
        if (schoolCode == null || schoolCode.isBlank() || schoolCode.strip().length() > 50) {
            return Optional.empty();
        }
        String code = schoolCode.strip();
        Optional<School> school = schoolRepository.findBySchoolCode(code)
                .or(() -> schoolRepository.findBySchoolCode(code.toUpperCase(Locale.ROOT)));
        return school.map(s -> {
            List<SubscriptionPlan> active = activeCustomPlans(s.getId());
            Map<UUID, Map<SubscriptionStatus, Long>> usage = usage(active.stream().map(SubscriptionPlan::getId).toList());
            return new CustomPlanContext(new SchoolRef(s.getId(), s.getSchoolCode(), s.getSchoolName()),
                    active.stream().map(v -> versionRow(v, usage)).toList());
        });
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Comparison compare(List<UUID> planIds) {
        List<UUID> ids = planIds == null ? List.of() : new ArrayList<>(new LinkedHashSet<>(planIds));
        ids.removeIf(Objects::isNull);
        if (ids.size() < 2 || ids.size() > PlanManagementViews.MAX_COMPARE) {
            throw new BusinessException("PLAN_COMPARE", "Choose two to " + PlanManagementViews.MAX_COMPARE
                    + " plan versions to compare.");
        }
        Map<UUID, SubscriptionPlan> byId = planRepository.findWithFeaturesByIdIn(ids).stream()
                .collect(Collectors.toMap(SubscriptionPlan::getId, p -> p));
        if (byId.size() != ids.size()) {
            throw new ResourceNotFoundException("SubscriptionPlan", ids);
        }
        List<SubscriptionPlan> plans = ids.stream().map(byId::get).toList();

        Map<UUID, SubscriptionFeature> features = new HashMap<>();
        plans.forEach(p -> p.getFeatures().forEach(pf -> features.put(pf.getFeature().getId(), pf.getFeature())));
        List<SubscriptionFeature> ordered = features.values().stream().sorted(FEATURE_ORDER).toList();
        List<CompareRow> rows = new ArrayList<>();
        for (SubscriptionFeature f : ordered) {
            List<CompareCell> cells = plans.stream().map(p -> p.getFeatures().stream()
                    .filter(pf -> pf.getFeature().getId().equals(f.getId())).findFirst()
                    .map(pf -> new CompareCell(true, pf.isIncluded(), pf.getUsageLimit()))
                    .orElse(new CompareCell(false, false, null))).toList();
            rows.add(new CompareRow(module(f), f.getFeatureCode(), f.getName(), f.getStatus() == FeatureStatus.ACTIVE, cells));
        }
        return new Comparison(rows(plans), rows);
    }

    // ====================================================================== manage (pages)

    @Override
    public UUID createPlan(String planCode, PlanTerms terms) {
        String code = planCode(planCode);
        lockCode(code);
        if (planRepository.findMaxVersionByPlanCode(code) != null) {
            throw new DuplicateResourceException("Plan code " + code
                    + " already exists. Open that plan and create a new version instead.");
        }
        Terms t = validate(terms, Set.of());
        SubscriptionPlanResponse created = planService.createPlan(new CreateSubscriptionPlanRequest(code, t.name,
                t.description, t.cycle, t.price, t.currency, t.trialDays, t.effectiveFrom, t.tier, false, null, t.features));
        recordCreate(created, null);
        return created.id();
    }

    @Override
    public void updateDraft(UUID planId, long expectedVersion, PlanTerms terms) {
        SubscriptionPlan p = planRepository.findForChange(planId)
                .orElseThrow(() -> new ResourceNotFoundException("SubscriptionPlan", planId));
        checkVersion(p, expectedVersion);
        if (p.getStatus() != PlanStatus.DRAFT) {
            throw new BusinessException("PLAN_NOT_EDITABLE",
                    "Only a draft can be edited. Create a new version to change a published plan.");
        }
        if (subscriptionRepository.existsByPlan_Id(p.getId())) {
            throw new BusinessException("PLAN_NOT_EDITABLE",
                    "Subscriptions already use this version, so its terms are kept. Create a new version instead.");
        }
        Set<UUID> keptInactive = p.getFeatures().stream()
                .filter(pf -> pf.getFeature().getStatus() != FeatureStatus.ACTIVE)
                .map(pf -> pf.getFeature().getId()).collect(Collectors.toSet());
        Terms t = validate(terms, keptInactive);

        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> after = new LinkedHashMap<>();
        change(before, after, "name", p.getName(), t.name);
        change(before, after, "description", p.getDescription(), t.description);
        change(before, after, "billingCycle", p.getBillingCycle(), t.cycle);
        change(before, after, "basePrice", p.getBasePrice(), t.price);
        change(before, after, "currency", p.getCurrency(), t.currency);
        change(before, after, "trialDays", p.getTrialDays(), t.trialDays);
        change(before, after, "tier", p.getTier(), t.tier);
        change(before, after, "effectiveFrom", p.getEffectiveFrom(), t.effectiveFrom);
        p.setName(t.name);
        p.setDescription(t.description);
        p.setBillingCycle(t.cycle);
        p.setBasePrice(t.price);
        p.setCurrency(t.currency);
        p.setTrialDays(t.trialDays);
        p.setTier(t.tier);
        p.setEffectiveFrom(t.effectiveFrom);

        // Entitlements: a diff by feature, so a kept feature keeps its row (no delete + insert of the same pair).
        Map<UUID, PlanFeatureRequest> wanted = new LinkedHashMap<>();
        t.features.forEach(f -> wanted.put(f.featureId(), f));
        Set<String> added = new TreeSet<>();
        Set<String> removed = new TreeSet<>();
        Set<String> limits = new TreeSet<>();
        for (SubscriptionPlanFeature pf : new ArrayList<>(p.getFeatures())) {
            PlanFeatureRequest w = wanted.remove(pf.getFeature().getId());
            String fc = pf.getFeature().getFeatureCode();
            if (w == null) {
                p.getFeatures().remove(pf); // orphan removal deletes the row
                removed.add(fc);
                continue;
            }
            if (pf.isIncluded() != w.included()) {
                (w.included() ? added : removed).add(fc);
                pf.setIncluded(w.included());
            }
            if (!Objects.equals(pf.getUsageLimit(), w.usageLimit())) {
                limits.add(fc + " " + limitText(pf.getUsageLimit()) + " → " + limitText(w.usageLimit()));
                pf.setUsageLimit(w.usageLimit());
            }
        }
        for (PlanFeatureRequest w : wanted.values()) {
            SubscriptionFeature feature = t.featureEntities.get(w.featureId());
            p.addFeature(new SubscriptionPlanFeature(p, feature, w.included(), w.usageLimit()));
            if (w.included()) {
                added.add(feature.getFeatureCode());
            }
        }
        if (!added.isEmpty()) {
            after.put("featuresAdded", String.join(", ", added));
        }
        if (!removed.isEmpty()) {
            after.put("featuresRemoved", String.join(", ", removed));
        }
        if (!limits.isEmpty()) {
            after.put("limitsChanged", String.join("; ", limits));
        }
        if (after.isEmpty()) {
            return; // nothing changed: no audit row
        }
        after.put("code", p.getPlanCode());
        after.put("version", p.getVersion());
        audit.record(AUDIT_ENTITY, p.getId(), AdminAuditService.Action.UPDATE, before, after);
        log.info("Draft plan {} v{} updated: {}", p.getPlanCode(), p.getVersion(), after.keySet());
    }

    @Override
    public UUID createVersion(UUID sourcePlanId) {
        List<SubscriptionPlan> found = planRepository.findWithFeaturesByIdIn(List.of(sourcePlanId));
        if (found.isEmpty()) {
            throw new ResourceNotFoundException("SubscriptionPlan", sourcePlanId);
        }
        SubscriptionPlan src = found.get(0);
        lockCode(src.getPlanCode());
        if (src.getStatus() == PlanStatus.DRAFT && !subscriptionRepository.existsByPlan_Id(src.getId())) {
            throw new BusinessException("PLAN_STILL_DRAFT", "This version is still an unused draft. Edit it directly.");
        }
        Optional<SubscriptionPlan> openDraft = planRepository
                .findByPlanCodeAndStatusOrderByVersionDesc(src.getPlanCode(), PlanStatus.DRAFT).stream()
                .filter(v -> !v.getId().equals(src.getId()) && sameFamily(v, src)).findFirst();
        if (openDraft.isPresent()) {
            throw new BusinessException("PLAN_DRAFT_EXISTS", "Version " + openDraft.get().getVersion() + " of "
                    + src.getPlanCode() + " is already a draft. Edit or publish it instead of starting another one.");
        }
        // An exact copy of the entitlements, including features that have since become inactive in the catalogue:
        // the new version starts from the same terms, and nothing is dropped silently.
        List<PlanFeatureRequest> features = src.getFeatures().stream()
                .sorted(Comparator.comparing(SubscriptionPlanFeature::getFeature, FEATURE_ORDER))
                .map(pf -> new PlanFeatureRequest(pf.getFeature().getId(), pf.isIncluded(), pf.getUsageLimit()))
                .toList();
        LocalDate today = LocalDate.now(ZONE);
        LocalDate effectiveFrom = src.getEffectiveFrom() != null && src.getEffectiveFrom().isAfter(today)
                ? src.getEffectiveFrom() : today;
        SubscriptionPlanResponse created = planService.createPlan(new CreateSubscriptionPlanRequest(src.getPlanCode(),
                src.getName(), src.getDescription(), src.getBillingCycle(), src.getBasePrice(), src.getCurrency(),
                src.getTrialDays(), effectiveFrom, src.getTier(), src.isCustom(), src.getTargetSchoolId(), features));
        recordCreate(created, src.getPlanCode() + " v" + src.getVersion());
        return created.id();
    }

    @Override
    public String publish(UUID planId, Long expectedVersion, boolean deprecateOlderActive) {
        SubscriptionPlan p = planRepository.findById(planId)
                .orElseThrow(() -> new ResourceNotFoundException("SubscriptionPlan", planId));
        lockCode(p.getPlanCode());
        checkVersion(p, expectedVersion);
        if (p.getStatus() != PlanStatus.DRAFT) {
            throw new InvalidStateTransitionException("SubscriptionPlan", p.getStatus().name(), PlanStatus.ACTIVE.name());
        }
        List<SubscriptionPlan> older = olderActive(p, planRepository.findByPlanCodeAndStatusOrderByVersionDesc(
                p.getPlanCode(), PlanStatus.ACTIVE));
        planService.publishPlan(p.getId());
        String label = p.getPlanCode() + " v" + p.getVersion();
        List<String> olderLabels = older.stream().map(o -> "v" + o.getVersion()).toList();
        audit.record(AUDIT_ENTITY, p.getId(), AdminAuditService.Action.STATUS_CHANGE,
                AdminAuditService.values("status", PlanStatus.DRAFT),
                AdminAuditService.values("status", PlanStatus.ACTIVE, "code", p.getPlanCode(), "version", p.getVersion(),
                        "olderVersionsDeprecated", deprecateOlderActive && !older.isEmpty() ? String.join(", ", olderLabels) : null));
        if (deprecateOlderActive) {
            for (SubscriptionPlan o : older) {
                deprecateInternal(o, label);
            }
        }
        StringBuilder message = new StringBuilder(label + " published.");
        if (!older.isEmpty()) {
            message.append(deprecateOlderActive
                    ? " Deprecated " + String.join(", ", olderLabels) + "; their subscriptions are unchanged."
                    : " " + String.join(", ", olderLabels) + " stay active.");
        }
        return message.toString();
    }

    @Override
    public void deprecate(UUID planId, Long expectedVersion) {
        SubscriptionPlan p = planRepository.findById(planId)
                .orElseThrow(() -> new ResourceNotFoundException("SubscriptionPlan", planId));
        checkVersion(p, expectedVersion);
        if (p.getStatus() != PlanStatus.ACTIVE) {
            throw new InvalidStateTransitionException("SubscriptionPlan", p.getStatus().name(), PlanStatus.DEPRECATED.name());
        }
        deprecateInternal(p, null);
    }

    @Override
    public UUID createCustomPlan(UUID schoolId, PlanTerms terms, boolean deprecateOlderActive) {
        Terms t = validate(terms, Set.of());
        return createCustom(schoolId, t, deprecateOlderActive).id();
    }

    // ====================================================================== REST API

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Page<SubscriptionPlanResponse> apiListPlans(PlanStatus status, Pageable pageable) {
        Page<SubscriptionPlan> page = status != null
                ? planRepository.findByStatus(status, pageable)
                : planRepository.findAll(pageable);
        preloadFeatures(page.getContent());
        return page.map(mapper::toPlanResponse);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public SubscriptionPlanResponse apiGetPlan(UUID id) {
        return planService.getPlanById(id);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public List<SubscriptionPlanResponse> apiPlansByTier(PlanTier tier) {
        List<SubscriptionPlan> plans = planRepository.findByTier(tier);
        preloadFeatures(plans);
        return plans.stream().map(mapper::toPlanResponse).toList();
    }

    @Override
    public SubscriptionPlanResponse apiCreatePlan(CreateSubscriptionPlanRequest request) {
        String code = planCode(request.planCode());
        lockCode(code);
        boolean custom = Boolean.TRUE.equals(request.isCustom());
        UUID target = request.targetSchoolId();
        if (custom && target == null) {
            throw new BusinessException("PLAN_VALIDATION", "A custom plan needs the school it is for (targetSchoolId).");
        }
        if (!custom && target != null) {
            throw new BusinessException("PLAN_VALIDATION", "Only a custom plan can be limited to one school.");
        }
        if (custom && !schoolRepository.existsById(target)) {
            throw new BusinessException("PLAN_VALIDATION", "The school of this custom plan was not found.");
        }
        boolean otherFamily = planRepository.findByPlanCodeOrderByVersionDesc(code).stream()
                .anyMatch(v -> v.isCustom() != custom || !Objects.equals(v.getTargetSchoolId(), target));
        if (otherFamily) {
            throw new BusinessException("PLAN_VALIDATION", "Plan code " + code
                    + " belongs to a different plan (standard or custom, or another school). Use another code.");
        }
        Terms t = validate(request.name(), request.description(), request.billingCycle(), request.basePrice(),
                request.currency(), request.trialDays(), request.tier(), request.effectiveFrom(), request.features(), Set.of());
        SubscriptionPlanResponse created = planService.createPlan(new CreateSubscriptionPlanRequest(code, t.name,
                t.description, t.cycle, t.price, t.currency, t.trialDays, t.effectiveFrom, t.tier, custom, target, t.features));
        recordCreate(created, null);
        return created;
    }

    @Override
    public SubscriptionPlanResponse apiPublish(UUID id, boolean deprecateOlderActive) {
        publish(id, null, deprecateOlderActive);
        return planService.getPlanById(id);
    }

    @Override
    public SubscriptionPlanResponse apiDeprecate(UUID id) {
        deprecate(id, null);
        return planService.getPlanById(id);
    }

    @Override
    public SubscriptionPlanResponse apiCreateCustomPlan(CustomSchoolPlanRequest request, boolean deprecateOlderActive) {
        Terms t = validate(request.planName(), request.description(), request.billingCycle(), request.customBasePrice(),
                null, request.trialDays(), PlanTier.CUSTOM, null, request.features(), Set.of());
        SubscriptionPlanResponse created = createCustom(request.schoolId(), t, deprecateOlderActive);
        return planService.getPlanById(created.id());
    }

    // ====================================================================== changes (shared)

    private SubscriptionPlanResponse createCustom(UUID schoolId, Terms t, boolean deprecateOlderActive) {
        if (schoolId == null) {
            throw new BusinessException("PLAN_VALIDATION", "Choose the school this custom plan is for.");
        }
        School school = schoolRepository.findById(schoolId)
                .orElseThrow(() -> new BusinessException("PLAN_VALIDATION", "The school of this custom plan was not found."));
        planRepository.lockForPlanChange("custom-school:" + schoolId);
        List<SubscriptionPlan> older = activeCustomPlans(schoolId);
        // Existing behaviour: the custom plan is created and published at once (tier CUSTOM, starts today).
        SubscriptionPlanResponse created = planService.createCustomSchoolPlan(new CustomSchoolPlanRequest(schoolId,
                t.name, t.description, t.cycle, t.price, t.trialDays, t.features));
        boolean otherFamily = planRepository.findByPlanCodeOrderByVersionDesc(created.planCode()).stream()
                .anyMatch(v -> !v.isCustom() || !schoolId.equals(v.getTargetSchoolId()));
        if (otherFamily) { // the generated code is already used by another plan: roll everything back
            throw new BusinessException("PLAN_VALIDATION", "The generated plan code " + created.planCode()
                    + " is already used by another plan, so the custom plan was not created.");
        }
        String label = created.planCode() + " v" + created.version();
        List<SubscriptionPlan> superseded = older.stream().filter(o -> !o.getId().equals(created.id())).toList();
        audit.record(AUDIT_ENTITY, created.id(), AdminAuditService.Action.CREATE, null, withTerms(created,
                "targetSchool", school.getSchoolCode(),
                "olderVersionsDeprecated", deprecateOlderActive && !superseded.isEmpty()
                        ? superseded.stream().map(o -> o.getPlanCode() + " v" + o.getVersion()).collect(Collectors.joining(", "))
                        : null));
        if (deprecateOlderActive) {
            for (SubscriptionPlan o : superseded) {
                deprecateInternal(o, label);
            }
        }
        return created;
    }

    private void deprecateInternal(SubscriptionPlan p, String supersededBy) {
        planService.deprecatePlan(p.getId());
        audit.record(AUDIT_ENTITY, p.getId(), AdminAuditService.Action.STATUS_CHANGE,
                AdminAuditService.values("status", PlanStatus.ACTIVE),
                AdminAuditService.values("status", PlanStatus.DEPRECATED, "code", p.getPlanCode(), "version", p.getVersion(),
                        "effectiveTo", p.getEffectiveTo() == null ? null : p.getEffectiveTo().toString(),
                        "supersededBy", supersededBy));
    }

    private void recordCreate(SubscriptionPlanResponse created, String copiedFrom) {
        audit.record(AUDIT_ENTITY, created.id(), AdminAuditService.Action.CREATE, null,
                withTerms(created, "copiedFrom", copiedFrom));
    }

    private static Map<String, Object> withTerms(SubscriptionPlanResponse p, Object... extra) {
        Map<String, Object> values = AdminAuditService.values("code", p.planCode(), "version", p.version(),
                "name", p.name(), "status", p.status(), "billingCycle", p.billingCycle(),
                "basePrice", p.basePrice() == null ? null : p.basePrice().toPlainString(), "currency", p.currency(),
                "trialDays", p.trialDays(), "tier", p.tier(), "custom", p.isCustom() ? Boolean.TRUE : null,
                "effectiveFrom", p.effectiveFrom() == null ? null : p.effectiveFrom().toString(),
                "features", p.features() == null ? 0 : p.features().stream().filter(f -> f.isIncluded()).count());
        values.putAll(AdminAuditService.values(extra));
        return values;
    }

    /** One plan-management change per plan code at a time (see {@link SubscriptionPlanRepository#lockForPlanChange}). */
    private void lockCode(String code) {
        planRepository.lockForPlanChange("plan-code:" + code);
    }

    private static void checkVersion(SubscriptionPlan p, Long expected) {
        if (expected != null && !expected.equals(p.getVersionLock())) {
            throw new ObjectOptimisticLockingFailureException(SubscriptionPlan.class, p.getId());
        }
    }

    // ====================================================================== validation

    /** Validated, normalized terms. */
    private record Terms(String name, String description, BillingCycle cycle, BigDecimal price, String currency,
                         int trialDays, PlanTier tier, LocalDate effectiveFrom, List<PlanFeatureRequest> features,
                         Map<UUID, SubscriptionFeature> featureEntities) {
    }

    private Terms validate(PlanTerms terms, Set<UUID> keptInactive) {
        if (terms == null) {
            throw new BusinessException("PLAN_VALIDATION", "Enter the plan terms.");
        }
        List<PlanFeatureRequest> features = terms.entitlements() == null ? List.of() : terms.entitlements().stream()
                .map(e -> new PlanFeatureRequest(e.featureId(), true, e.usageLimit())).toList();
        return validate(terms.name(), terms.description(), terms.cycle(), terms.price(), terms.currency(),
                terms.trialDays(), terms.tier(), terms.effectiveFrom(), features, keptInactive);
    }

    /**
     * Server-side checks of plan terms (also for the REST API): name, description, billing cycle, price within
     * numeric(12, 2), a supported currency, trial days, and entitlements that exist, appear once, have a positive
     * usage limit or none, and are ACTIVE in the catalogue (an inactive feature already on a draft may stay).
     */
    private Terms validate(String name, String description, BillingCycle cycle, BigDecimal price, String currency,
                           Integer trialDays, PlanTier tier, LocalDate effectiveFrom, List<PlanFeatureRequest> requested,
                           Set<UUID> keptInactive) {
        String n = name == null ? "" : name.strip();
        if (n.isEmpty()) {
            throw new BusinessException("PLAN_VALIDATION", "Enter the plan name.");
        }
        if (n.length() > PlanManagementViews.MAX_NAME) {
            throw new BusinessException("PLAN_VALIDATION", "The plan name can be at most " + PlanManagementViews.MAX_NAME + " characters.");
        }
        String d = description == null || description.isBlank() ? null : description.strip();
        if (d != null && d.length() > PlanManagementViews.MAX_DESCRIPTION) {
            throw new BusinessException("PLAN_VALIDATION", "The description can be at most "
                    + PlanManagementViews.MAX_DESCRIPTION + " characters.");
        }
        if (cycle == null) {
            throw new BusinessException("PLAN_VALIDATION", "Choose the billing period.");
        }
        if (price == null) {
            throw new BusinessException("PLAN_VALIDATION", "Enter the price.");
        }
        if (price.signum() < 0 || price.compareTo(MAX_PRICE) > 0 || price.stripTrailingZeros().scale() > 2) {
            throw new BusinessException("PLAN_VALIDATION",
                    "Enter a price from 0 to 9,999,999,999.99 with at most two decimal places.");
        }
        String c = currency == null || currency.isBlank() ? PlanManagementViews.DEFAULT_CURRENCY
                : currency.strip().toUpperCase(Locale.ROOT);
        if (!PlanManagementViews.SUPPORTED_CURRENCIES.contains(c)) {
            throw new BusinessException("PLAN_VALIDATION", "Plans are billed in "
                    + String.join(", ", new TreeSet<>(PlanManagementViews.SUPPORTED_CURRENCIES)) + " only.");
        }
        int trial = trialDays == null ? 0 : trialDays;
        if (trial < 0) {
            throw new BusinessException("PLAN_VALIDATION", "Trial days cannot be negative.");
        }

        List<PlanFeatureRequest> features = requested == null ? List.of() : requested;
        Set<UUID> seen = new HashSet<>();
        for (PlanFeatureRequest f : features) {
            if (f == null || f.featureId() == null) {
                throw new BusinessException("PLAN_VALIDATION", "Every entitlement needs a feature.");
            }
            if (!seen.add(f.featureId())) {
                throw new BusinessException("PLAN_VALIDATION", "A feature can be listed only once in a plan.");
            }
            if (f.usageLimit() != null && f.usageLimit() < 1) {
                throw new BusinessException("PLAN_VALIDATION", "A usage limit must be 1 or more (leave it empty for unlimited).");
            }
        }
        Map<UUID, SubscriptionFeature> entities = new HashMap<>();
        if (!seen.isEmpty()) {
            featureRepository.findAllById(seen).forEach(f -> entities.put(f.getId(), f));
        }
        for (PlanFeatureRequest f : features) {
            SubscriptionFeature feature = entities.get(f.featureId());
            if (feature == null) {
                throw new BusinessException("PLAN_VALIDATION", "A selected feature no longer exists in the catalogue.");
            }
            if (feature.getStatus() != FeatureStatus.ACTIVE && !keptInactive.contains(feature.getId())) {
                throw new BusinessException("PLAN_VALIDATION", "Feature " + feature.getFeatureCode()
                        + " is inactive in the catalogue and cannot be added to a plan.");
            }
        }
        return new Terms(n, d, cycle, price.setScale(2, java.math.RoundingMode.UNNECESSARY), c, trial,
                tier == null ? PlanTier.CUSTOM : tier, effectiveFrom == null ? LocalDate.now(ZONE) : effectiveFrom,
                List.copyOf(features), entities);
    }

    private static String planCode(String raw) {
        String code = raw == null ? "" : raw.strip().toUpperCase(Locale.ROOT);
        if (!PLAN_CODE.matcher(code).matches()) {
            throw new BusinessException("PLAN_VALIDATION",
                    "Enter a plan code of up to 50 capital letters, digits, hyphens or underscores, for example GROWTH_ANNUAL.");
        }
        return code;
    }

    private static void change(Map<String, Object> before, Map<String, Object> after, String key, Object from, Object to) {
        boolean same = from instanceof BigDecimal a && to instanceof BigDecimal b ? a.compareTo(b) == 0 : Objects.equals(from, to);
        if (!same) {
            before.put(key, auditText(from));
            after.put(key, auditText(to));
        }
    }

    private static Object auditText(Object value) {
        if (value == null) {
            return "—";
        }
        if (value instanceof BigDecimal b) {
            return b.toPlainString();
        }
        if (value instanceof Enum<?> e) {
            return e.name();
        }
        if (value instanceof String s && s.length() > 500) {
            return s.substring(0, 500);
        }
        return value instanceof Number || value instanceof Boolean ? value : String.valueOf(value);
    }

    private static String limitText(Integer limit) {
        return limit == null ? "unlimited" : String.valueOf(limit);
    }

    // ====================================================================== read helpers

    private static final Comparator<SubscriptionFeature> FEATURE_ORDER = Comparator
            .comparingInt(SubscriptionFeature::getDisplayOrder).thenComparing(SubscriptionFeature::getFeatureCode);

    private static Specification<SubscriptionPlan> search(Criteria c) {
        return (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            if (c != null) {
                if (c.q() != null && !c.q().isBlank()) {
                    String like = "%" + c.q().strip().toLowerCase(Locale.ROOT)
                            .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
                    where.add(cb.or(cb.like(cb.lower(root.get("planCode")), like, '\\'),
                            cb.like(cb.lower(root.get("name")), like, '\\')));
                }
                if (c.status() != null) {
                    where.add(cb.equal(root.get("status"), c.status()));
                }
                if (c.cycle() != null) {
                    where.add(cb.equal(root.get("billingCycle"), c.cycle()));
                }
                if (c.tier() != null) {
                    where.add(cb.equal(root.get("tier"), c.tier()));
                }
                if (c.custom() != null) {
                    where.add(cb.equal(root.get("isCustom"), c.custom()));
                }
            }
            return cb.and(where.toArray(new Predicate[0]));
        };
    }

    /** Directory rows with their counts and school names, in a fixed number of queries. */
    private List<PlanRow> rows(List<SubscriptionPlan> plans) {
        if (plans.isEmpty()) {
            return List.of();
        }
        List<UUID> ids = plans.stream().map(SubscriptionPlan::getId).toList();
        Map<UUID, Long> included = new HashMap<>();
        for (Object[] row : planFeatureRepository.countIncludedByPlanIds(ids)) {
            included.put((UUID) row[0], ((Number) row[1]).longValue());
        }
        Map<UUID, Map<SubscriptionStatus, Long>> usage = usage(ids);
        Map<UUID, School> schools = schools(plans.stream().map(SubscriptionPlan::getTargetSchoolId)
                .filter(Objects::nonNull).collect(Collectors.toSet()));
        return plans.stream().map(p -> {
            Map<SubscriptionStatus, Long> u = usage.getOrDefault(p.getId(), Map.of());
            School s = p.getTargetSchoolId() == null ? null : schools.get(p.getTargetSchoolId());
            return new PlanRow(p.getId(), p.getPlanCode(), p.getVersion(), p.getName(), p.getStatus(), p.getBillingCycle(),
                    p.getBasePrice(), p.getCurrency(), p.getTrialDays(), p.getTier(), p.isCustom(),
                    s == null ? null : s.getSchoolName(), included.getOrDefault(p.getId(), 0L), inUse(u), total(u),
                    p.getEffectiveFrom(), p.getEffectiveTo(), p.getUpdatedAt());
        }).toList();
    }

    private Map<UUID, Map<SubscriptionStatus, Long>> usage(Collection<UUID> planIds) {
        if (planIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Map<SubscriptionStatus, Long>> usage = new HashMap<>();
        for (Object[] row : subscriptionRepository.countByPlanIdsGroupedByStatus(planIds)) {
            usage.computeIfAbsent((UUID) row[0], k -> new EnumMap<>(SubscriptionStatus.class))
                    .put((SubscriptionStatus) row[1], ((Number) row[2]).longValue());
        }
        return usage;
    }

    private static long total(Map<SubscriptionStatus, Long> usage) {
        return usage.values().stream().mapToLong(Long::longValue).sum();
    }

    private static long inUse(Map<SubscriptionStatus, Long> usage) {
        return PlanManagementViews.IN_USE.stream().mapToLong(s -> usage.getOrDefault(s, 0L)).sum();
    }

    private Map<UUID, School> schools(Set<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, School> schools = new HashMap<>();
        schoolRepository.findAllById(ids).forEach(s -> schools.put(s.getId(), s));
        return schools;
    }

    private Map<UUID, String> names(Set<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, String> names = new HashMap<>();
        userRepository.findAllById(ids).forEach(u -> names.put(u.getId(), u.getFullName()));
        return names;
    }

    private static VersionRow versionRow(SubscriptionPlan v, Map<UUID, Map<SubscriptionStatus, Long>> usage) {
        return new VersionRow(v.getId(), v.getVersion(), v.getName(), v.getStatus(), v.getBillingCycle(), v.getBasePrice(),
                v.getCurrency(), v.getEffectiveFrom(), v.getEffectiveTo(), total(usage.getOrDefault(v.getId(), Map.of())));
    }

    /** Same plan: same code, and the same standard/custom kind and target school. */
    private static boolean sameFamily(SubscriptionPlan a, SubscriptionPlan b) {
        return a.getPlanCode().equals(b.getPlanCode()) && a.isCustom() == b.isCustom()
                && Objects.equals(a.getTargetSchoolId(), b.getTargetSchoolId());
    }

    /** The ACTIVE versions of the same plan with a lower version number (the ones a publish may supersede). */
    private static List<SubscriptionPlan> olderActive(SubscriptionPlan p, List<SubscriptionPlan> versions) {
        return versions.stream().filter(v -> v.getStatus() == PlanStatus.ACTIVE && !v.getId().equals(p.getId())
                && v.getVersion() < p.getVersion() && sameFamily(v, p)).toList();
    }

    private List<SubscriptionPlan> activeCustomPlans(UUID schoolId) {
        return planRepository.findByIsCustomTrueAndTargetSchoolId(schoolId).stream()
                .filter(v -> v.getStatus() == PlanStatus.ACTIVE)
                .sorted(Comparator.comparing(SubscriptionPlan::getPlanCode).thenComparing(SubscriptionPlan::getVersion,
                        Comparator.reverseOrder()))
                .toList();
    }

    private void preloadFeatures(List<SubscriptionPlan> plans) {
        if (!plans.isEmpty()) {
            planRepository.findWithFeaturesByIdIn(plans.stream().map(SubscriptionPlan::getId).toList());
        }
    }

    private static String module(SubscriptionFeature f) {
        return f.getParentModuleCode() == null || f.getParentModuleCode().isBlank() ? GENERAL_MODULE : f.getParentModuleCode();
    }

    private static List<ModuleGroup> modules(Collection<SubscriptionPlanFeature> features) {
        Map<String, List<Entitlement>> groups = new LinkedHashMap<>();
        features.stream().sorted(Comparator.comparing(SubscriptionPlanFeature::getFeature, FEATURE_ORDER)).forEach(pf -> {
            SubscriptionFeature f = pf.getFeature();
            groups.computeIfAbsent(module(f), k -> new ArrayList<>()).add(new Entitlement(f.getId(), f.getFeatureCode(),
                    f.getName(), f.getDescription(), f.getCategory(), pf.isIncluded(), pf.getUsageLimit(),
                    f.getStatus() == FeatureStatus.ACTIVE));
        });
        return groups.entrySet().stream().map(e -> new ModuleGroup(e.getKey(), List.copyOf(e.getValue()))).toList();
    }

    private List<AuditEntry> history(List<AuditLog> rows, Map<UUID, String> names) {
        return rows.stream().map(a -> new AuditEntry(a.getAction(),
                a.getPerformedBy() == null ? "System" : names.getOrDefault(a.getPerformedBy(), "Unknown user"),
                a.getCreatedAt(), details(a))).toList();
    }

    private Map<String, String> details(AuditLog a) {
        Map<String, String> details = new LinkedHashMap<>();
        addValues(details, a.getOldValue(), "Before: ");
        addValues(details, a.getNewValue(), "");
        return details;
    }

    private void addValues(Map<String, String> into, String json, String prefix) {
        if (json == null || json.isBlank()) {
            return;
        }
        try {
            Map<String, Object> values = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() { });
            values.forEach((k, v) -> {
                if (AUDIT_KEYS.contains(k) && v != null) {
                    into.put(prefix + k, String.valueOf(v));
                }
            });
        } catch (Exception unreadable) {
            // Rows that are not a JSON object are shown without details.
        }
    }
}
