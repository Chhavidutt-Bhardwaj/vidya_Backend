package com.vidya.master.subscription.service;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.common.util.CodeGenerator;
import com.vidya.master.audit.service.AdminAuditService;
import com.vidya.master.audit.service.AdminAuditService.Action;
import com.vidya.master.school.entity.School;
import com.vidya.master.school.repository.SchoolRepository;
import com.vidya.master.subscription.dto.SchoolSubscriptionResponse;
import com.vidya.master.subscription.dto.SubscribeSchoolRequest;
import com.vidya.master.subscription.entity.SchoolSubscription;
import com.vidya.master.subscription.entity.SubscriptionPlan;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.master.subscription.mapper.SubscriptionMapper;
import com.vidya.master.subscription.repository.SchoolSubscriptionRepository;
import com.vidya.master.subscription.repository.SubscriptionPlanRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Implementation of {@link SchoolSubscriptionService} managing school subscriptions,
 * plan billing snapshots, and status transitions.
 */
@Service
@Slf4j
@Transactional(transactionManager = "masterTransactionManager")
public class SchoolSubscriptionServiceImpl implements SchoolSubscriptionService {

    private final SchoolRepository schoolRepository;
    private final SubscriptionPlanRepository subscriptionPlanRepository;
    private final SchoolSubscriptionRepository schoolSubscriptionRepository;
    private final SubscriptionMapper subscriptionMapper;
    /** Null only in unit tests built with the four-argument constructor. */
    private final AdminAuditService audit;

    /**
     * Clears cached effective access when a subscription starts or changes status, so feature-gated permissions
     * follow the subscription at once (a suspension is not delayed by the access cache TTL). The listener runs after
     * commit. Field-injected and optional so the unit-test constructors are unchanged.
     */
    @Autowired(required = false)
    private org.springframework.context.ApplicationEventPublisher eventPublisher;

    @Autowired
    public SchoolSubscriptionServiceImpl(SchoolRepository schoolRepository,
                                         SubscriptionPlanRepository subscriptionPlanRepository,
                                         SchoolSubscriptionRepository schoolSubscriptionRepository,
                                         SubscriptionMapper subscriptionMapper,
                                         AdminAuditService audit) {
        this.schoolRepository = schoolRepository;
        this.subscriptionPlanRepository = subscriptionPlanRepository;
        this.schoolSubscriptionRepository = schoolSubscriptionRepository;
        this.subscriptionMapper = subscriptionMapper;
        this.audit = audit;
    }

    /** For unit tests that do not exercise the audit trail. */
    public SchoolSubscriptionServiceImpl(SchoolRepository schoolRepository,
                                         SubscriptionPlanRepository subscriptionPlanRepository,
                                         SchoolSubscriptionRepository schoolSubscriptionRepository,
                                         SubscriptionMapper subscriptionMapper) {
        this(schoolRepository, subscriptionPlanRepository, schoolSubscriptionRepository, subscriptionMapper, null);
    }

    // ------------------------------------------------------------------ create

    @Override
    public SchoolSubscriptionResponse subscribeSchool(SubscribeSchoolRequest request) {
        return subscribeSchool(request, "SUBSCRIBE");
    }

    @Override
    public SchoolSubscriptionResponse subscribeSchool(SubscribeSchoolRequest request, String origin) {
        log.info("Subscribing school [{}] to plan [{}]", request.schoolId(), request.planId());
        School school = schoolRepository.findById(request.schoolId())
                .orElseThrow(() -> new ResourceNotFoundException("School", request.schoolId()));
        lockSchool(school.getId());

        SubscriptionPlan plan = subscriptionPlanRepository.findById(request.planId())
                .orElseThrow(() -> new ResourceNotFoundException("SubscriptionPlan", request.planId()));
        LocalDate today = LocalDate.now();
        SubscriptionRules.requireSubscribable(plan, school.getId(), request.billingCycle(), today);
        requireNoCurrent(school, null);

        SubscriptionPricing.Quote quote = SubscriptionPricing.price(plan, request.discountAmount(),
                request.discountReason());

        LocalDate trialEndDate = null;
        SubscriptionStatus initialStatus = SubscriptionStatus.ACTIVE;
        if (request.isTrial() && plan.getTrialDays() > 0) {
            trialEndDate = today.plusDays(plan.getTrialDays());
            initialStatus = SubscriptionStatus.TRIAL;
        }

        SchoolSubscription saved = create(school, plan, quote, today, initialStatus, request.autoRenew(), trialEndDate);
        record(saved, Action.CREATE, null, withExtras(snapshot(saved, school), "origin", origin,
                "discountReason", quote.discountReason()));
        log.info("Subscription created with ID: [{}] and code: [{}]", saved.getId(), saved.getSubscriptionCode());
        return subscriptionMapper.toSubscriptionResponse(saved);
    }

    @Override
    public SchoolSubscriptionResponse renewSubscription(UUID subscriptionId, BigDecimal discountAmount, String discountReason) {
        SchoolSubscription previous = find(subscriptionId);
        School school = school(previous.getSchoolId());
        lockSchool(school.getId());
        LocalDate today = LocalDate.now();

        String refusal = SubscriptionRules.renewalRefusal(previous.getSubscriptionCode(), previous.getStatus(),
                previous.getEndDate(), today);
        if (refusal != null) {
            throw new BusinessException("SUBSCRIPTION_RENEWAL", refusal);
        }
        SubscriptionPlan plan = previous.getPlan();
        SubscriptionRules.requireRenewable(plan, school.getId());
        if (previous.getBillingCycle() != plan.getBillingCycle()) {
            throw new BusinessException("SUBSCRIPTION_RENEWAL", previous.getSubscriptionCode() + " was billed " + previous.getBillingCycle()
                    + " on a plan priced for " + plan.getBillingCycle() + "; renew it with a plan change instead.");
        }
        requireNoCurrent(school, previous.getStatus() == SubscriptionStatus.EXPIRED ? null : previous.getId());

        SubscriptionPricing.Quote quote = SubscriptionPricing.price(plan, discountAmount, discountReason);
        LocalDate start = previous.getEndDate() != null && !previous.getEndDate().isBefore(today) ? previous.getEndDate() : today;

        if (previous.getStatus() != SubscriptionStatus.EXPIRED) {
            SubscriptionStatus before = previous.getStatus();
            previous.setStatus(SubscriptionStatus.EXPIRED);
            schoolSubscriptionRepository.save(previous);
            record(previous, Action.STATUS_CHANGE, AdminAuditService.values("status", before),
                    AdminAuditService.values("code", previous.getSubscriptionCode(), "school", school.getSchoolCode(),
                            "schoolId", school.getId(), "status", SubscriptionStatus.EXPIRED, "reason", "Renewed"));
        }
        SchoolSubscription renewal = create(school, plan, quote, start, SubscriptionStatus.ACTIVE, previous.isAutoRenew(), null);
        record(renewal, Action.CREATE, null, withExtras(snapshot(renewal, school), "origin", "RENEWAL",
                "renewedFrom", previous.getSubscriptionCode(), "discountReason", quote.discountReason()));
        // the renewed row records its successor (the audit trail of the earlier row links to the new one)
        record(previous, Action.UPDATE, null, AdminAuditService.values("code", previous.getSubscriptionCode(),
                "school", school.getSchoolCode(), "schoolId", school.getId(), "renewedBy", renewal.getSubscriptionCode()));
        log.info("Subscription [{}] renewed as [{}]", previous.getSubscriptionCode(), renewal.getSubscriptionCode());
        return subscriptionMapper.toSubscriptionResponse(renewal);
    }

    // ------------------------------------------------------------------ read

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public SchoolSubscriptionResponse getActiveSubscriptionForSchool(UUID schoolId) {
        List<SchoolSubscription> active = schoolSubscriptionRepository.findActiveSubscriptionsBySchoolId(schoolId);
        if (active.isEmpty()) {
            throw new ResourceNotFoundException("Active Subscription for school", schoolId);
        }
        return subscriptionMapper.toSubscriptionResponse(active.get(0));
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Page<SchoolSubscriptionResponse> getSubscriptionHistory(UUID schoolId, Pageable pageable) {
        Page<SchoolSubscription> page = schoolSubscriptionRepository.findBySchoolId(schoolId, pageable);
        return page.map(subscriptionMapper::toSubscriptionResponse);
    }

    // ------------------------------------------------------------------ status changes

    @Override
    public SchoolSubscriptionResponse cancelSubscription(UUID subscriptionId) {
        return cancelSubscription(subscriptionId, null);
    }

    @Override
    public SchoolSubscriptionResponse cancelSubscription(UUID subscriptionId, String reason) {
        log.info("Cancelling subscription: [{}]", subscriptionId);
        SchoolSubscription subscription = find(subscriptionId);
        lockSchool(subscription.getSchoolId());
        SubscriptionRules.requireTransition(subscription.getStatus(), SubscriptionRules.CURRENT, SubscriptionStatus.CANCELLED);
        SchoolSubscription updated = change(subscription, SubscriptionStatus.CANCELLED, reason);
        updated.setAutoRenew(false); // as before: a cancelled subscription never renews
        return subscriptionMapper.toSubscriptionResponse(schoolSubscriptionRepository.save(updated));
    }

    @Override
    public SchoolSubscriptionResponse activateSubscription(UUID subscriptionId) {
        log.info("Activating subscription: [{}]", subscriptionId);
        SchoolSubscription subscription = find(subscriptionId);
        lockSchool(subscription.getSchoolId());
        SubscriptionRules.requireTransition(subscription.getStatus(), EnumSet.of(SubscriptionStatus.TRIAL,
                SubscriptionStatus.PAYMENT_PENDING, SubscriptionStatus.PAST_DUE), SubscriptionStatus.ACTIVE);
        return subscriptionMapper.toSubscriptionResponse(schoolSubscriptionRepository.save(
                change(subscription, SubscriptionStatus.ACTIVE, null)));
    }

    @Override
    public SchoolSubscriptionResponse suspendSubscription(UUID subscriptionId, String reason) {
        SchoolSubscription subscription = find(subscriptionId);
        lockSchool(subscription.getSchoolId());
        SubscriptionRules.requireTransition(subscription.getStatus(), SubscriptionRules.SUSPENDABLE, SubscriptionStatus.SUSPENDED);
        return subscriptionMapper.toSubscriptionResponse(schoolSubscriptionRepository.save(
                change(subscription, SubscriptionStatus.SUSPENDED, reason)));
    }

    @Override
    public SchoolSubscriptionResponse reactivateSubscription(UUID subscriptionId, String reason) {
        SchoolSubscription subscription = find(subscriptionId);
        lockSchool(subscription.getSchoolId());
        SubscriptionRules.requireTransition(subscription.getStatus(), EnumSet.of(SubscriptionStatus.SUSPENDED), SubscriptionStatus.ACTIVE);
        return subscriptionMapper.toSubscriptionResponse(schoolSubscriptionRepository.save(
                change(subscription, SubscriptionStatus.ACTIVE, reason)));
    }

    @Override
    public void lockSchool(UUID schoolId) {
        schoolSubscriptionRepository.lockForSchoolChange("school-subscription:" + schoolId);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public java.util.Map<UUID, com.vidya.master.subscription.dto.SubscriptionSummary> getCurrentSubscriptions(
            java.util.Collection<UUID> schoolIds) {
        if (schoolIds == null || schoolIds.isEmpty()) {
            return java.util.Map.of();
        }
        return schoolSubscriptionRepository.findSummariesBySchoolIds(schoolIds).stream()
                .collect(java.util.stream.Collectors.toMap(
                        com.vidya.master.subscription.dto.SubscriptionSummaryRow::schoolId,
                        com.vidya.master.subscription.dto.SubscriptionSummaryRow::toSummary,
                        (a, b) -> com.vidya.master.subscription.dto.SubscriptionSummary.CURRENT_FIRST.compare(a, b) <= 0 ? a : b));
    }

    // ------------------------------------------------------------------ internals

    /**
     * Refuses a new current subscription while the school already has one. {@code allowed} is a current subscription
     * that the caller is about to close in the same transaction (a renewal).
     */
    private void requireNoCurrent(School school, UUID allowed) {
        List<SchoolSubscription> current = schoolSubscriptionRepository
                .findBySchoolIdAndStatusInOrderByCreatedAtDesc(school.getId(), SubscriptionRules.CURRENT);
        List<SchoolSubscription> others = current.stream().filter(s -> !s.getId().equals(allowed)).toList();
        if (current.size() > 1) {
            throw new BusinessException("SUBSCRIPTION_DUPLICATES", school.getSchoolCode() + " has " + current.size()
                    + " current subscriptions (" + codes(current) + "). Resolve them before adding or renewing one.");
        }
        if (!others.isEmpty()) {
            SchoolSubscription existing = others.get(0);
            throw new BusinessException("SUBSCRIPTION_CURRENT_EXISTS", school.getSchoolCode() + " already has the current subscription "
                    + existing.getSubscriptionCode() + " (" + existing.getStatus() + "). Cancel it, renew it or change its plan instead.");
        }
    }

    private SchoolSubscription create(School school, SubscriptionPlan plan, SubscriptionPricing.Quote quote, LocalDate start,
                                      SubscriptionStatus status, boolean autoRenew, LocalDate trialEndDate) {
        SchoolSubscription subscription = new SchoolSubscription(
                generateUniqueSubscriptionCode(),
                school.getId(),
                plan,
                plan.getPlanCode(),
                plan.getVersion(),
                start,
                SubscriptionRules.endDate(start, plan.getBillingCycle()),
                plan.getBillingCycle(),
                quote.subtotal(),
                quote.discount(),
                quote.tax(),
                quote.total(),
                plan.getCurrency(),
                status,
                autoRenew,
                trialEndDate
        );
        SchoolSubscription saved = schoolSubscriptionRepository.save(subscription);
        publishAccessChange("Subscription " + saved.getSubscriptionCode() + " created as " + status);
        return saved;
    }

    private SchoolSubscription change(SchoolSubscription subscription, SubscriptionStatus to, String reason) {
        SubscriptionStatus from = subscription.getStatus();
        subscription.setStatus(to);
        School school = schoolRepository.findById(subscription.getSchoolId()).orElse(null);
        record(subscription, Action.STATUS_CHANGE, AdminAuditService.values("status", from),
                AdminAuditService.values("code", subscription.getSubscriptionCode(),
                        "school", school != null ? school.getSchoolCode() : null, "schoolId", subscription.getSchoolId(),
                        "status", to, "reason", blankToNull(reason)));
        publishAccessChange("Subscription " + subscription.getSubscriptionCode() + " " + from + " -> " + to);
        return subscription;
    }

    private void publishAccessChange(String reason) {
        if (eventPublisher != null) {
            eventPublisher.publishEvent(com.vidya.security.access.service.AccessChangedEvent.all(reason));
        }
    }

    private SchoolSubscription find(UUID id) {
        return schoolSubscriptionRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("SchoolSubscription", id));
    }

    private School school(UUID id) {
        return schoolRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("School", id));
    }

    private void record(SchoolSubscription s, Action action, Map<String, ?> before, Map<String, ?> after) {
        if (audit != null) {
            audit.record(AUDIT_ENTITY, s.getId(), action, before, after);
        }
    }

    /** The audited terms of a subscription. */
    static Map<String, Object> snapshot(SchoolSubscription s, School school) {
        return AdminAuditService.values("code", s.getSubscriptionCode(), "school", school.getSchoolCode(),
                "schoolId", s.getSchoolId(), "plan", s.getPlanCode() + " v" + s.getPlanVersion(), "status", s.getStatus(),
                "billingCycle", s.getBillingCycle(), "baseAmount", s.getBaseAmount(), "discountAmount", s.getDiscountAmount(),
                "taxAmount", s.getTaxAmount(), "finalAmount", s.getFinalAmount(), "currency", s.getCurrency(),
                "startDate", str(s.getStartDate()), "endDate", str(s.getEndDate()), "trialEndDate", str(s.getTrialEndDate()),
                "autoRenew", s.isAutoRenew());
    }

    private static Map<String, Object> withExtras(Map<String, Object> base, Object... keyValues) {
        base.putAll(AdminAuditService.values(keyValues));
        return base;
    }

    private static String codes(List<SchoolSubscription> subs) {
        return subs.stream().map(SchoolSubscription::getSubscriptionCode).collect(Collectors.joining(", "));
    }

    private static String str(Object value) {
        return value == null ? null : value.toString();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private String generateUniqueSubscriptionCode() {
        String code;
        int attempts = 0;
        do {
            code = CodeGenerator.subscriptionCode();
            attempts++;
            if (attempts > 10) {
                throw new IllegalStateException("Failed to generate unique subscription code after 10 attempts");
            }
        } while (schoolSubscriptionRepository.findBySubscriptionCode(code).isPresent());
        return code;
    }
}
