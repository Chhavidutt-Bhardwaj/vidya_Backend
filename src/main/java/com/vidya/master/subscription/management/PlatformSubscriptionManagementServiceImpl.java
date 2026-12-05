package com.vidya.master.subscription.management;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.master.audit.entity.AuditLog;
import com.vidya.master.audit.repository.AuditLogRepository;
import com.vidya.master.audit.service.AdminAuditService;
import com.vidya.master.audit.service.AdminAuditService.Action;
import com.vidya.master.payment.entity.PaymentTransaction;
import com.vidya.master.payment.repository.PaymentTransactionRepository;
import com.vidya.master.school.entity.School;
import com.vidya.master.school.repository.SchoolRepository;
import com.vidya.master.subscription.dto.SchoolFeatureOverrideRequest;
import com.vidya.master.subscription.dto.SchoolFeatureOverrideResponse;
import com.vidya.master.subscription.dto.SchoolSubscriptionResponse;
import com.vidya.master.subscription.dto.SubscribeSchoolRequest;
import com.vidya.master.subscription.entity.FeatureStatus;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.SchoolSubscription;
import com.vidya.master.subscription.entity.SchoolSubscriptionFeatureOverride;
import com.vidya.master.subscription.entity.SubscriptionFeature;
import com.vidya.master.subscription.entity.SubscriptionPlan;
import com.vidya.master.subscription.entity.SubscriptionPlanFeature;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Criteria;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Duplicate;
import com.vidya.master.subscription.management.SubscriptionManagementViews.EntitlementGroup;
import com.vidya.master.subscription.management.SubscriptionManagementViews.EntitlementLine;
import com.vidya.master.subscription.management.SubscriptionManagementViews.FeatureOption;
import com.vidya.master.subscription.management.SubscriptionManagementViews.OverrideLine;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Overview;
import com.vidya.master.subscription.management.SubscriptionManagementViews.PaymentLine;
import com.vidya.master.subscription.management.SubscriptionManagementViews.PlanOption;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Preview;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Report;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Row;
import com.vidya.master.subscription.management.SubscriptionManagementViews.SchoolRef;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Source;
import com.vidya.master.subscription.management.SubscriptionManagementViews.SubscribeCommand;
import com.vidya.master.subscription.management.SubscriptionManagementViews.SubscribeContext;
import com.vidya.master.subscription.management.SubscriptionManagementViews.SubscriptionDetail;
import com.vidya.master.subscription.repository.SchoolSubscriptionFeatureOverrideRepository;
import com.vidya.master.subscription.repository.SchoolSubscriptionRepository;
import com.vidya.master.subscription.repository.SubscriptionFeatureRepository;
import com.vidya.master.subscription.repository.SubscriptionPlanRepository;
import com.vidya.master.subscription.service.SchoolSubscriptionService;
import com.vidya.master.subscription.service.SubscriptionEntitlementService;
import com.vidya.master.subscription.service.SubscriptionPricing;
import com.vidya.master.subscription.service.SubscriptionRules;
import com.vidya.security.accessmanagement.AccessManagementViews.AuditEntry;
import com.vidya.security.repository.PlatformUserRepository;
import com.vidya.security.user.PlatformUserDetails;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** See {@link PlatformSubscriptionManagementService}. */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(transactionManager = "masterTransactionManager")
public class PlatformSubscriptionManagementServiceImpl implements PlatformSubscriptionManagementService {

    private static final String GENERAL_MODULE = "GENERAL";
    private static final Set<String> AUDIT_KEYS = Set.of("code", "school", "plan", "status", "billingCycle", "baseAmount",
            "discountAmount", "discountReason", "taxAmount", "finalAmount", "currency", "startDate", "endDate",
            "trialEndDate", "autoRenew", "origin", "reason", "renewedFrom", "renewedBy", "replacedBy", "featureCode",
            "enabled", "usageLimit", "notes", "subscription");

    private final SchoolSubscriptionRepository subscriptionRepository;
    private final SubscriptionPlanRepository planRepository;
    private final SubscriptionFeatureRepository featureRepository;
    private final SchoolSubscriptionFeatureOverrideRepository overrideRepository;
    private final SchoolRepository schoolRepository;
    private final PaymentTransactionRepository paymentRepository;
    private final PlatformUserRepository userRepository;
    private final AuditLogRepository auditLogRepository;
    private final SchoolSubscriptionService subscriptionService;
    private final SubscriptionEntitlementService entitlementService;
    private final com.vidya.master.subscription.mapper.SubscriptionMapper mapper;
    private final AdminAuditService audit;
    private final ObjectMapper objectMapper;

    // ====================================================================== reads

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Overview overview() {
        Map<SubscriptionStatus, Long> counts = new EnumMap<>(SubscriptionStatus.class);
        for (Object[] row : subscriptionRepository.countGroupedByStatus()) {
            counts.put((SubscriptionStatus) row[0], ((Number) row[1]).longValue());
        }
        LocalDate today = LocalDate.now();
        return new Overview(counts,
                subscriptionRepository.count(report(Report.PAST_END, today)),
                subscriptionRepository.count(report(Report.TRIAL_ENDED, today)),
                subscriptionRepository.count(report(Report.ENDING_SOON, today)),
                subscriptionRepository.findSchoolsWithSeveral(SubscriptionRules.CURRENT).size());
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Page<Row> subscriptions(Criteria criteria, Pageable pageable) {
        LocalDate today = LocalDate.now();
        Page<SchoolSubscription> page = subscriptionRepository.findAll(search(criteria, today), pageable);
        Map<UUID, School> schools = schools(page.getContent().stream().map(SchoolSubscription::getSchoolId).collect(Collectors.toSet()));
        return page.map(s -> row(s, schools.get(s.getSchoolId()), today));
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public List<Duplicate> duplicates() {
        List<UUID> schoolIds = subscriptionRepository.findSchoolsWithSeveral(SubscriptionRules.CURRENT).stream()
                .map(r -> (UUID) r[0]).toList();
        if (schoolIds.isEmpty()) {
            return List.of();
        }
        LocalDate today = LocalDate.now();
        Map<UUID, School> schools = schools(new HashSet<>(schoolIds));
        Map<UUID, List<SchoolSubscription>> bySchool = subscriptionRepository
                .findWithPlanBySchoolIdInAndStatusIn(schoolIds, SubscriptionRules.CURRENT).stream()
                .collect(Collectors.groupingBy(SchoolSubscription::getSchoolId, LinkedHashMap::new, Collectors.toList()));
        return schoolIds.stream().map(id -> new Duplicate(ref(schools.get(id), id),
                bySchool.getOrDefault(id, List.of()).stream().map(s -> row(s, schools.get(id), today)).toList())).toList();
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public List<String> planCodes() {
        return subscriptionRepository.findDistinctPlanCodes();
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Optional<SubscriptionDetail> subscription(UUID subscriptionId) {
        Optional<SchoolSubscription> found = subscriptionRepository.findWithPlanById(subscriptionId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        SchoolSubscription s = found.get();
        LocalDate today = LocalDate.now();
        School school = schoolRepository.findById(s.getSchoolId()).orElse(null);
        SubscriptionPlan plan = planRepository.findWithFeaturesByIdIn(Set.of(s.getPlan().getId())).stream().findFirst()
                .orElse(s.getPlan());
        List<SubscriptionFeature> catalog = featureRepository.findAllByOrderByDisplayOrderAsc();
        List<SchoolSubscriptionFeatureOverride> overrides = overrideRepository.findBySchoolId(s.getSchoolId());
        List<SchoolSubscription> schoolSubs = subscriptionRepository.findBySchoolIdOrderByCreatedAtDesc(s.getSchoolId());
        List<PaymentTransaction> payments = paymentRepository.findBySubscriptionIdOrderByCreatedAtDesc(s.getId());

        List<AuditLog> auditRows = new ArrayList<>(auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(
                SchoolSubscriptionService.AUDIT_ENTITY, s.getId(), PageRequest.of(0, SubscriptionManagementViews.HISTORY)).getContent());
        auditRows.addAll(auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(
                OVERRIDE_AUDIT_ENTITY, s.getSchoolId(), PageRequest.of(0, SubscriptionManagementViews.HISTORY)).getContent());
        auditRows.sort(Comparator.comparing(AuditLog::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())));
        if (auditRows.size() > SubscriptionManagementViews.HISTORY) {
            auditRows = auditRows.subList(0, SubscriptionManagementViews.HISTORY);
        }
        Set<UUID> actors = new HashSet<>();
        auditRows.stream().map(AuditLog::getPerformedBy).filter(Objects::nonNull).forEach(actors::add);
        overrides.stream().map(SchoolSubscriptionFeatureOverride::getOverriddenBy).filter(Objects::nonNull).forEach(actors::add);
        if (s.getCreatedBy() != null) {
            actors.add(s.getCreatedBy());
        }
        Map<UUID, String> names = names(actors);

        int currentCount = (int) schoolSubs.stream().filter(x -> SubscriptionRules.CURRENT.contains(x.getStatus())).count();
        String renewRestriction = renewRestriction(s, plan, schoolSubs, today);
        LocalDate renewalStart = null;
        SubscriptionPricing.Quote renewalQuote = null;
        if (renewRestriction == null) {
            renewalStart = s.getEndDate() != null && !s.getEndDate().isBefore(today) ? s.getEndDate() : today;
            renewalQuote = SubscriptionPricing.price(plan, null, null);
        }
        Row self = row(s, school, today);
        return Optional.of(new SubscriptionDetail(s.getId(), s.getSubscriptionCode(), s.getVersion() == null ? 0 : s.getVersion(),
                ref(school, s.getSchoolId()), plan.getId(), s.getPlanCode(), s.getPlanVersion(), plan.getName(), plan.getStatus(),
                plan.isCustom(), s.getStatus(), s.getBillingCycle(), s.getBaseAmount(), s.getDiscountAmount(),
                discountReason(auditRows, s.getId()), s.getTaxAmount(), s.getFinalAmount(), s.getCurrency(), s.getStartDate(),
                s.getEndDate(), s.getTrialEndDate(), s.isAutoRenew(), s.getCreatedAt(),
                s.getCreatedBy() == null ? null : names.get(s.getCreatedBy()), s.getUpdatedAt(),
                self.pastEnd(), self.trialEnded(), self.endingSoon(),
                entitlements(s, plan, catalog, overrides), overrideLines(overrides, catalog, names), featureOptions(catalog),
                payments.stream().map(PlatformSubscriptionManagementServiceImpl::paymentLine).toList(),
                history(auditRows, names), schoolSubs.stream().map(x -> row(x, school, today)).toList(), currentCount,
                renewRestriction, renewalStart, renewalQuote));
    }

    // ====================================================================== prepare a change

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Optional<SubscribeContext> subscribeContext(String schoolCode) {
        if (schoolCode == null || schoolCode.isBlank()) {
            return Optional.empty();
        }
        return schoolRepository.findBySchoolCode(schoolCode.strip().toUpperCase(Locale.ROOT))
                .or(() -> schoolRepository.findBySchoolCode(schoolCode.strip()))
                .map(this::context);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public SubscribeContext changePlanContext(UUID subscriptionId) {
        SchoolSubscription s = find(subscriptionId);
        return context(school(s.getSchoolId()));
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Preview preview(UUID schoolId, SubscribeCommand command) {
        School school = school(schoolId);
        SubscriptionPlan plan = plan(command.planId());
        LocalDate today = LocalDate.now();
        SubscriptionRules.requireSubscribable(plan, school.getId(), null, today);
        requireTrialSupported(plan, command.trial());
        SubscriptionPricing.Quote quote = SubscriptionPricing.price(plan, command.discount(), command.discountReason());
        boolean trial = command.trial() && plan.getTrialDays() > 0;
        return new Preview(option(plan), quote, trial, trial ? today.plusDays(plan.getTrialDays()) : null, today,
                SubscriptionRules.endDate(today, plan.getBillingCycle()));
    }

    // ====================================================================== changes

    @Override
    public UUID create(UUID schoolId, SubscribeCommand command) {
        return subscribe(schoolId, command, "PLATFORM").id();
    }

    @Override
    public void cancel(UUID subscriptionId, Long expectedVersion, String reason) {
        SchoolSubscription s = findForChange(subscriptionId, expectedVersion);
        subscriptionService.cancelSubscription(s.getId(), requireReason(reason, "cancelling"));
    }

    @Override
    public void suspend(UUID subscriptionId, Long expectedVersion, String reason) {
        SchoolSubscription s = findForChange(subscriptionId, expectedVersion);
        subscriptionService.suspendSubscription(s.getId(), requireReason(reason, "suspending"));
    }

    @Override
    public void reactivate(UUID subscriptionId, Long expectedVersion, String reason) {
        SchoolSubscription s = findForChange(subscriptionId, expectedVersion);
        subscriptionService.reactivateSubscription(s.getId(), optionalReason(reason));
    }

    @Override
    public UUID renew(UUID subscriptionId, Long expectedVersion, BigDecimal discount, String discountReason) {
        SchoolSubscription s = findForChange(subscriptionId, expectedVersion);
        return subscriptionService.renewSubscription(s.getId(), discount, discountReason).id();
    }

    @Override
    public UUID changePlan(UUID subscriptionId, Long expectedVersion, SubscribeCommand command, String reason) {
        SchoolSubscription current = findForChange(subscriptionId, expectedVersion);
        subscriptionService.lockSchool(current.getSchoolId());
        if (!SubscriptionRules.CURRENT.contains(current.getStatus())) {
            throw new InvalidStateTransitionException("SchoolSubscription", current.getStatus().name(), "CHANGE_PLAN");
        }
        if (command.planId() != null && command.planId().equals(current.getPlan().getId())) {
            throw new BusinessException("SUBSCRIPTION_CHANGE_PLAN",
                    "That is the current plan version. Choose a different plan, or renew to start a new period on the same plan.");
        }
        String why = requireReason(reason, "changing the plan");
        // validated before anything changes, so a refused plan never leaves the school without its subscription
        SubscriptionPlan plan = plan(command.planId());
        SubscriptionRules.requireSubscribable(plan, current.getSchoolId(), null, LocalDate.now());
        requireTrialSupported(plan, command.trial());

        subscriptionService.cancelSubscription(current.getId(), "Plan changed to " + SubscriptionRules.label(plan) + ": " + why);
        SchoolSubscriptionResponse replacement = subscribe(current.getSchoolId(), command,
                "CHANGE_PLAN from " + current.getSubscriptionCode());
        School school = school(current.getSchoolId());
        audit.record(SchoolSubscriptionService.AUDIT_ENTITY, current.getId(), Action.UPDATE, null,
                AdminAuditService.values("code", current.getSubscriptionCode(), "school", school.getSchoolCode(),
                        "schoolId", school.getId(), "replacedBy", replacement.subscriptionCode(), "reason", why));
        return replacement.id();
    }

    @Override
    public void saveOverride(UUID subscriptionId, String featureCode, boolean enabled, Integer usageLimit, String notes) {
        SchoolSubscription s = find(subscriptionId);
        override(s.getSchoolId(), new SchoolFeatureOverrideRequest(featureCode, enabled, usageLimit, null, notes));
    }

    @Override
    public void removeOverride(UUID subscriptionId, String featureCode, String reason) {
        SchoolSubscription s = find(subscriptionId);
        if (!removeOverrideOf(s.getSchoolId(), featureCode, optionalReason(reason))) {
            throw new BusinessException("FEATURE_OVERRIDE", "There is no override of " + code(featureCode) + " to remove.");
        }
    }

    // ====================================================================== REST

    @Override
    public SchoolSubscriptionResponse apiSubscribe(UUID schoolId, SubscribeSchoolRequest request) {
        School school = school(schoolId);
        SubscriptionPlan plan = plan(request.planId());
        requireTrialSupported(plan, request.isTrial());
        return subscriptionService.subscribeSchool(new SubscribeSchoolRequest(school.getId(), request.planId(),
                request.billingCycle(), request.discountAmount(), request.autoRenew(), request.isTrial(),
                request.discountReason()), "API");
    }

    @Override
    public SchoolSubscriptionResponse apiCancel(UUID schoolId, UUID subscriptionId) {
        SchoolSubscription s = find(subscriptionId);
        if (!s.getSchoolId().equals(schoolId)) {
            // never reveal or change a subscription through another school's URL
            throw new ResourceNotFoundException("SchoolSubscription", subscriptionId);
        }
        return subscriptionService.cancelSubscription(s.getId(), "Cancelled through the API");
    }

    @Override
    public SchoolFeatureOverrideResponse apiOverride(UUID schoolId, SchoolFeatureOverrideRequest request) {
        return override(school(schoolId).getId(), request);
    }

    @Override
    public void apiRemoveOverride(UUID schoolId, String featureCode) {
        removeOverrideOf(school(schoolId).getId(), featureCode, null);
    }

    // ====================================================================== change helpers

    private SchoolSubscriptionResponse subscribe(UUID schoolId, SubscribeCommand command, String origin) {
        School school = school(schoolId);
        SubscriptionPlan plan = plan(command.planId());
        requireTrialSupported(plan, command.trial());
        return subscriptionService.subscribeSchool(new SubscribeSchoolRequest(school.getId(), plan.getId(), null,
                command.discount(), command.autoRenew(), command.trial(), command.discountReason()), origin);
    }

    private SchoolFeatureOverrideResponse override(UUID schoolId, SchoolFeatureOverrideRequest request) {
        String code = code(request.featureCode());
        if (request.notes() != null && request.notes().length() > SubscriptionManagementViews.MAX_NOTES) {
            throw new BusinessException("FEATURE_OVERRIDE", "Notes can have at most " + SubscriptionManagementViews.MAX_NOTES + " characters.");
        }
        School school = school(schoolId);
        subscriptionService.lockSchool(school.getId());
        Optional<SchoolSubscriptionFeatureOverride> before = overrideRepository.findBySchoolIdAndFeatureCode(school.getId(), code);
        Map<String, Object> old = before.map(o -> AdminAuditService.values("enabled", o.isEnabled(),
                "usageLimit", o.getCustomUsageLimit(), "notes", o.getNotes())).orElse(null);
        SchoolFeatureOverrideResponse saved = entitlementService.overrideSchoolFeature(school.getId(),
                new SchoolFeatureOverrideRequest(code, request.isEnabled(), request.customUsageLimit(), request.addonPrice(),
                        blank(request.notes())), currentUserId());
        audit.record(OVERRIDE_AUDIT_ENTITY, school.getId(), before.isPresent() ? Action.UPDATE : Action.CREATE, old,
                AdminAuditService.values("featureCode", code, "school", school.getSchoolCode(), "schoolId", school.getId(),
                        "subscription", currentCode(school.getId()), "enabled", saved.isEnabled(),
                        "usageLimit", saved.customUsageLimit(), "notes", saved.notes()));
        return saved;
    }

    private boolean removeOverrideOf(UUID schoolId, String featureCode, String reason) {
        String code = code(featureCode);
        School school = school(schoolId);
        subscriptionService.lockSchool(school.getId());
        Optional<SchoolSubscriptionFeatureOverride> before = overrideRepository.findBySchoolIdAndFeatureCode(school.getId(), code);
        if (before.isEmpty()) {
            return false;
        }
        entitlementService.removeSchoolFeatureOverride(school.getId(), code);
        audit.record(OVERRIDE_AUDIT_ENTITY, school.getId(), Action.DELETE,
                AdminAuditService.values("enabled", before.get().isEnabled(), "usageLimit", before.get().getCustomUsageLimit(),
                        "notes", before.get().getNotes()),
                AdminAuditService.values("featureCode", code, "school", school.getSchoolCode(), "schoolId", school.getId(),
                        "subscription", currentCode(school.getId()), "reason", reason));
        return true;
    }

    private String currentCode(UUID schoolId) {
        return subscriptionRepository.findBySchoolIdAndStatusInOrderByCreatedAtDesc(schoolId, SubscriptionRules.CURRENT)
                .stream().findFirst().map(SchoolSubscription::getSubscriptionCode).orElse(null);
    }

    private SchoolSubscription findForChange(UUID id, Long expectedVersion) {
        SchoolSubscription s = find(id);
        if (expectedVersion == null || !expectedVersion.equals(s.getVersion())) {
            throw new ObjectOptimisticLockingFailureException(SchoolSubscription.class, id);
        }
        return s;
    }

    private static void requireTrialSupported(SubscriptionPlan plan, boolean trial) {
        if (trial && plan.getTrialDays() <= 0) {
            throw new BusinessException("SUBSCRIPTION_ELIGIBILITY", SubscriptionRules.label(plan) + " has no trial period.");
        }
    }

    private static String requireReason(String reason, String action) {
        String r = blank(reason);
        if (r == null) {
            throw new BusinessException("SUBSCRIPTION_REASON", "Give a reason for " + action + ".");
        }
        if (r.length() > SubscriptionManagementViews.MAX_REASON) {
            throw new BusinessException("SUBSCRIPTION_REASON", "The reason can have at most " + SubscriptionManagementViews.MAX_REASON + " characters.");
        }
        return r;
    }

    private static String optionalReason(String reason) {
        String r = blank(reason);
        if (r != null && r.length() > SubscriptionManagementViews.MAX_REASON) {
            throw new BusinessException("SUBSCRIPTION_REASON", "The reason can have at most " + SubscriptionManagementViews.MAX_REASON + " characters.");
        }
        return r;
    }

    // ====================================================================== read helpers

    private SubscribeContext context(School school) {
        LocalDate today = LocalDate.now();
        List<SubscriptionPlan> plans = planRepository.findAll(eligiblePlans(school.getId(), today),
                Sort.by("isCustom").descending().and(Sort.by("planCode", "version")));
        List<Row> current = subscriptionRepository.findBySchoolIdAndStatusInOrderByCreatedAtDesc(school.getId(), SubscriptionRules.CURRENT)
                .stream().map(s -> row(s, school, today)).toList();
        return new SubscribeContext(ref(school, school.getId()), plans.stream().map(PlatformSubscriptionManagementServiceImpl::option).toList(), current);
    }

    private static Specification<SubscriptionPlan> eligiblePlans(UUID schoolId, LocalDate today) {
        return (root, query, cb) -> cb.and(
                cb.equal(root.get("status"), PlanStatus.ACTIVE),
                cb.or(cb.isNull(root.get("effectiveFrom")), cb.lessThanOrEqualTo(root.get("effectiveFrom"), today)),
                cb.or(cb.isNull(root.get("effectiveTo")), cb.greaterThanOrEqualTo(root.get("effectiveTo"), today)),
                cb.or(cb.isFalse(root.get("isCustom")), cb.equal(root.get("targetSchoolId"), schoolId)));
    }

    private static Specification<SchoolSubscription> search(Criteria c, LocalDate today) {
        return (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            if (c != null) {
                if (c.q() != null && !c.q().isBlank()) {
                    String like = "%" + c.q().strip().toLowerCase(Locale.ROOT)
                            .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
                    Subquery<UUID> schools = query.subquery(UUID.class);
                    Root<School> school = schools.from(School.class);
                    schools.select(school.get("id")).where(cb.or(
                            cb.like(cb.lower(school.get("schoolName")), like, '\\'),
                            cb.like(cb.lower(school.get("schoolCode")), like, '\\')));
                    where.add(cb.or(cb.like(cb.lower(root.get("subscriptionCode")), like, '\\'),
                            root.get("schoolId").in(schools)));
                }
                if (c.status() != null) {
                    where.add(cb.equal(root.get("status"), c.status()));
                }
                if (c.planCode() != null && !c.planCode().isBlank()) {
                    where.add(cb.equal(root.get("planCode"), c.planCode().strip()));
                }
                if (c.cycle() != null) {
                    where.add(cb.equal(root.get("billingCycle"), c.cycle()));
                }
                if (c.report() != null) {
                    where.add(report(c.report(), today).toPredicate(root, query, cb));
                }
            }
            return cb.and(where.toArray(Predicate[]::new));
        };
    }

    private static Specification<SchoolSubscription> report(Report report, LocalDate today) {
        return (root, query, cb) -> switch (report) {
            case PAST_END -> cb.and(root.get("status").in(SubscriptionRules.CURRENT), cb.lessThan(root.get("endDate"), today));
            case TRIAL_ENDED -> cb.and(cb.equal(root.get("status"), SubscriptionStatus.TRIAL),
                    cb.lessThan(root.get("trialEndDate"), today));
            case ENDING_SOON -> cb.and(root.get("status").in(SubscriptionRules.CURRENT),
                    cb.between(root.get("endDate"), today, today.plusDays(SubscriptionRules.RENEWAL_WINDOW_DAYS)));
        };
    }

    private static Row row(SchoolSubscription s, School school, LocalDate today) {
        boolean current = SubscriptionRules.CURRENT.contains(s.getStatus());
        boolean pastEnd = current && s.getEndDate() != null && s.getEndDate().isBefore(today);
        boolean trialEnded = s.getStatus() == SubscriptionStatus.TRIAL && s.getTrialEndDate() != null && s.getTrialEndDate().isBefore(today);
        boolean endingSoon = current && s.getEndDate() != null && !s.getEndDate().isBefore(today)
                && !s.getEndDate().isAfter(today.plusDays(SubscriptionRules.RENEWAL_WINDOW_DAYS));
        return new Row(s.getId(), s.getSubscriptionCode(), s.getSchoolId(), school == null ? null : school.getSchoolCode(),
                school == null ? null : school.getSchoolName(), s.getPlan() == null ? null : s.getPlan().getId(), s.getPlanCode(),
                s.getPlanVersion(), s.getStatus(), s.getBillingCycle(), s.getFinalAmount(), s.getCurrency(), s.getStartDate(),
                s.getEndDate(), s.getTrialEndDate(), s.isAutoRenew(), pastEnd, trialEnded, endingSoon);
    }

    private static SchoolRef ref(School school, UUID id) {
        return school == null ? new SchoolRef(id, null, "Unknown school", null)
                : new SchoolRef(school.getId(), school.getSchoolCode(), school.getSchoolName(),
                school.getStatus() == null ? null : school.getStatus().name());
    }

    private static PlanOption option(SubscriptionPlan p) {
        return new PlanOption(p.getId(), p.getPlanCode(), p.getVersion(), p.getName(), p.getTier(), p.getBillingCycle(),
                p.getBasePrice(), p.getCurrency(), p.getTrialDays(), p.isCustom());
    }

    /** Why the subscription cannot be renewed now (mirrors the service's renewal rules); null when it can. */
    private static String renewRestriction(SchoolSubscription s, SubscriptionPlan plan, List<SchoolSubscription> schoolSubs, LocalDate today) {
        String refusal = SubscriptionRules.renewalRefusal(s.getSubscriptionCode(), s.getStatus(), s.getEndDate(), today);
        if (refusal != null) {
            return refusal;
        }
        try {
            SubscriptionRules.requireRenewable(plan, s.getSchoolId());
        } catch (BusinessException ex) {
            return ex.getMessage();
        }
        if (s.getBillingCycle() != plan.getBillingCycle()) {
            return "This subscription's billing period differs from its plan's; change the plan instead.";
        }
        List<SchoolSubscription> current = schoolSubs.stream().filter(x -> SubscriptionRules.CURRENT.contains(x.getStatus())).toList();
        if (current.size() > 1) {
            return "The school has " + current.size() + " current subscriptions. Resolve them first.";
        }
        if (!current.isEmpty() && !current.get(0).getId().equals(s.getId())) {
            return "The school already has the current subscription " + current.get(0).getSubscriptionCode() + ".";
        }
        return null;
    }

    private static List<EntitlementGroup> entitlements(SchoolSubscription s, SubscriptionPlan plan, List<SubscriptionFeature> catalog,
                                                       List<SchoolSubscriptionFeatureOverride> overrides) {
        // The plan grants features only while the subscription is TRIAL or ACTIVE (the entitlement service's rule).
        boolean grants = SubscriptionRules.ENTITLING.contains(s.getStatus());
        Map<String, SubscriptionPlanFeature> inPlan = new HashMap<>();
        if (plan.getFeatures() != null) {
            for (SubscriptionPlanFeature pf : plan.getFeatures()) {
                if (pf.getFeature() != null) {
                    inPlan.put(pf.getFeature().getFeatureCode(), pf);
                }
            }
        }
        Map<String, SchoolSubscriptionFeatureOverride> byCode = overrides.stream()
                .collect(Collectors.toMap(SchoolSubscriptionFeatureOverride::getFeatureCode, Function.identity(), (a, b) -> a));
        Map<String, List<EntitlementLine>> groups = new LinkedHashMap<>();
        for (SubscriptionFeature f : catalog) {
            SubscriptionPlanFeature pf = inPlan.get(f.getFeatureCode());
            SchoolSubscriptionFeatureOverride o = byCode.get(f.getFeatureCode());
            boolean included = pf != null && pf.isIncluded();
            if (!included && o == null) {
                continue;
            }
            boolean active = f.getStatus() == FeatureStatus.ACTIVE;
            boolean enabled;
            Integer limit;
            Source source;
            if (!active) {
                enabled = false;
                limit = null;
                source = Source.INACTIVE;
            } else if (!grants) {
                // a subscription that is not TRIAL or ACTIVE grants nothing; an override cannot bypass that
                enabled = false;
                limit = null;
                source = Source.NONE;
            } else if (o != null) {
                enabled = o.isEnabled();
                limit = o.getCustomUsageLimit();
                source = Source.OVERRIDE;
            } else {
                enabled = true;
                limit = pf.getUsageLimit();
                source = Source.PLAN;
            }
            groups.computeIfAbsent(module(f), k -> new ArrayList<>()).add(new EntitlementLine(f.getFeatureCode(), f.getName(),
                    active, included, included ? pf.getUsageLimit() : null, enabled, limit, source));
        }
        return groups.entrySet().stream().map(e -> new EntitlementGroup(e.getKey(), List.copyOf(e.getValue()))).toList();
    }

    private static List<OverrideLine> overrideLines(List<SchoolSubscriptionFeatureOverride> overrides, List<SubscriptionFeature> catalog,
                                                    Map<UUID, String> names) {
        Map<String, SubscriptionFeature> features = catalog.stream()
                .collect(Collectors.toMap(SubscriptionFeature::getFeatureCode, Function.identity(), (a, b) -> a));
        return overrides.stream().sorted(Comparator.comparing(SchoolSubscriptionFeatureOverride::getFeatureCode)).map(o -> {
            SubscriptionFeature f = features.get(o.getFeatureCode());
            return new OverrideLine(o.getFeatureCode(), f == null ? o.getFeatureCode() : f.getName(),
                    f != null && f.getStatus() == FeatureStatus.ACTIVE, o.isEnabled(), o.getCustomUsageLimit(), o.getAddonPrice(),
                    o.getNotes(), o.getOverriddenBy() == null ? null : names.get(o.getOverriddenBy()), o.getUpdatedAt());
        }).toList();
    }

    private static List<FeatureOption> featureOptions(List<SubscriptionFeature> catalog) {
        return catalog.stream().map(f -> new FeatureOption(f.getFeatureCode(), f.getName(), module(f),
                f.getStatus() == FeatureStatus.ACTIVE)).toList();
    }

    private static PaymentLine paymentLine(PaymentTransaction p) {
        return new PaymentLine(p.getTransactionCode(), p.getAmount(), p.getCurrency(), p.getStatus(),
                p.getPaymentProvider() == null ? null : p.getPaymentProvider().name(),
                p.getPaymentMethod() == null ? null : p.getPaymentMethod().name(), p.getCreatedAt(), p.getCompletedAt());
    }

    private static String module(SubscriptionFeature f) {
        if (f.getParentModuleCode() != null && !f.getParentModuleCode().isBlank()) {
            return f.getParentModuleCode();
        }
        return f.getCategory() != null ? f.getCategory().name() : GENERAL_MODULE;
    }

    private String discountReason(List<AuditLog> rows, UUID subscriptionId) {
        for (AuditLog a : rows) {
            if (subscriptionId.equals(a.getEntityId()) && SchoolSubscriptionService.AUDIT_ENTITY.equals(a.getEntityType())
                    && Action.CREATE.name().equals(a.getAction())) {
                Object reason = readValues(a.getNewValue()).get("discountReason");
                return reason == null ? null : reason.toString();
            }
        }
        return null;
    }

    private List<AuditEntry> history(List<AuditLog> rows, Map<UUID, String> names) {
        return rows.stream().map(a -> new AuditEntry(
                OVERRIDE_AUDIT_ENTITY.equals(a.getEntityType()) ? "OVERRIDE_" + a.getAction() : a.getAction(),
                a.getPerformedBy() == null ? "System" : names.getOrDefault(a.getPerformedBy(), "Unknown user"),
                a.getCreatedAt(), details(a))).toList();
    }

    private Map<String, String> details(AuditLog a) {
        Map<String, String> details = new LinkedHashMap<>();
        readValues(a.getOldValue()).forEach((k, v) -> {
            if (AUDIT_KEYS.contains(k) && v != null) {
                details.put("Before: " + k, String.valueOf(v));
            }
        });
        readValues(a.getNewValue()).forEach((k, v) -> {
            if (AUDIT_KEYS.contains(k) && v != null) {
                details.put(k, String.valueOf(v));
            }
        });
        return details;
    }

    private Map<String, Object> readValues(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() { });
        } catch (Exception unreadable) {
            return Map.of();
        }
    }

    private Map<UUID, String> names(Set<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, String> names = new HashMap<>();
        userRepository.findAllById(ids).forEach(u -> names.put(u.getId(), u.getFullName()));
        return names;
    }

    private Map<UUID, School> schools(Set<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, School> schools = new HashMap<>();
        schoolRepository.findAllById(ids).forEach(s -> schools.put(s.getId(), s));
        return schools;
    }

    private SchoolSubscription find(UUID id) {
        return subscriptionRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("SchoolSubscription", id));
    }

    private School school(UUID id) {
        if (id == null) {
            throw new BusinessException("SUBSCRIPTION_ELIGIBILITY", "Choose a school.");
        }
        return schoolRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("School", id));
    }

    private SubscriptionPlan plan(UUID id) {
        if (id == null) {
            throw new BusinessException("SUBSCRIPTION_ELIGIBILITY", "Choose a plan.");
        }
        return planRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("SubscriptionPlan", id));
    }

    private static String code(String featureCode) {
        if (featureCode == null || featureCode.isBlank()) {
            throw new BusinessException("FEATURE_OVERRIDE", "Choose a feature.");
        }
        return featureCode.strip().toUpperCase(Locale.ROOT);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static UUID currentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof PlatformUserDetails user ? user.getUserId() : null;
    }
}
