package com.vidya.master.onboarding.management;

import com.vidya.common.api.ApiResponseCode;
import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.master.onboarding.entity.OnboardingActivity;
import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.onboarding.entity.SchoolOnboarding;
import com.vidya.master.onboarding.repository.OnboardingActivityRepository;
import com.vidya.master.onboarding.repository.SchoolOnboardingRepository;
import com.vidya.master.payment.dto.ManualPaymentConfirmRequest;
import com.vidya.master.payment.dto.PaymentTransactionResponse;
import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.payment.entity.PaymentTransaction;
import com.vidya.master.payment.repository.PaymentTransactionRepository;
import com.vidya.master.payment.service.PaymentRules;
import com.vidya.master.payment.service.PaymentService;
import com.vidya.master.provisioning.entity.TenantProvisioning;
import com.vidya.master.provisioning.repository.TenantProvisioningRepository;
import com.vidya.master.school.dto.SchoolAddressResponse;
import com.vidya.master.school.dto.SchoolBoardAffiliationResponse;
import com.vidya.master.school.dto.SchoolContactResponse;
import com.vidya.master.school.dto.SchoolDocumentResponse;
import com.vidya.master.school.entity.School;
import com.vidya.master.school.repository.SchoolAddressRepository;
import com.vidya.master.school.repository.SchoolBoardAffiliationRepository;
import com.vidya.master.school.repository.SchoolContactDetailRepository;
import com.vidya.master.school.repository.SchoolDocumentRepository;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.SchoolSubscription;
import com.vidya.master.subscription.entity.SubscriptionPlan;
import com.vidya.master.subscription.repository.SchoolSubscriptionRepository;
import com.vidya.master.subscription.repository.SubscriptionPlanRepository;
import com.vidya.master.tenant.entity.Tenant;
import com.vidya.master.tenant.repository.TenantRepository;
import com.vidya.master.workflow.dto.WorkflowActivateRequest;
import com.vidya.master.workflow.dto.WorkflowActivationResponse;
import com.vidya.master.workflow.dto.WorkflowPaymentInitiateRequest;
import com.vidya.master.workflow.dto.WorkflowPaymentInitiateResponse;
import com.vidya.master.workflow.service.ProvisioningRunCheck;
import com.vidya.master.workflow.service.SchoolOnboardingWorkflowService;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.repository.PlatformUserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * {@link OnboardingManagementService}: read models built with a fixed number of queries per page (no
 * per-row look-ups), and the look-up-then-delegate actions. State changes always go through the existing
 * workflow and payment services, which validate the transition and write the audit trail.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OnboardingManagementServiceImpl implements OnboardingManagementService {

    /** Initial administrator roles (as accepted by SchoolAdminProvisioningService). */
    private static final Set<PlatformRole> SCHOOL_ADMIN_ROLES = EnumSet.of(PlatformRole.SCHOOL_OWNER, PlatformRole.SCHOOL_ADMIN);

    /**
     * Activity metadata keys shown on the detail page. Everything else (e-mail addresses, raw error texts,
     * database names, community member ids, amounts without currency) stays in the stored record only.
     */
    private static final List<String> SAFE_DETAIL_KEYS = List.of(
            "reason", "notes", "planCode", "planVersion", "subscriptionCode", "transactionCode", "provider",
            "reference", "tenantCode", "stepName", "schoolCode", "source", "role", "discount", "discountReason");

    private static final int MAX_RECENT = 50;

    private final SchoolOnboardingRepository onboardingRepository;
    private final OnboardingActivityRepository activityRepository;
    private final SchoolContactDetailRepository contactRepository;
    private final SchoolAddressRepository addressRepository;
    private final SchoolBoardAffiliationRepository boardRepository;
    private final SchoolDocumentRepository documentRepository;
    private final SchoolSubscriptionRepository subscriptionRepository;
    private final SubscriptionPlanRepository planRepository;
    private final PaymentTransactionRepository paymentRepository;
    private final TenantRepository tenantRepository;
    private final TenantProvisioningRepository provisioningRepository;
    private final PlatformUserRepository userRepository;
    private final SchoolOnboardingWorkflowService workflowService;
    private final PaymentService paymentService;

    // ================================================================== overview

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public OnboardingViews.Overview overview(int recentLimit) {
        Map<OnboardingStatus, Long> byStatus = new EnumMap<>(OnboardingStatus.class);
        for (OnboardingStatus status : OnboardingStatus.values()) {
            byStatus.put(status, 0L);
        }
        for (Object[] row : onboardingRepository.countGroupedByStatus()) {
            if (row[0] instanceof OnboardingStatus status && row[1] instanceof Number n) {
                byStatus.put(status, n.longValue());
            }
        }
        Map<OnboardingStage, Long> byStage = new EnumMap<>(OnboardingStage.class);
        long total = 0;
        for (OnboardingStage stage : OnboardingStage.values()) {
            long sum = stage.statuses().stream().mapToLong(byStatus::get).sum();
            byStage.put(stage, sum);
            total += sum;
        }
        int limit = Math.max(1, Math.min(recentLimit, MAX_RECENT));
        List<OnboardingActivity> recent = activityRepository.findRecent(PageRequest.of(0, limit));
        Map<UUID, String> names = names(recent.stream().map(OnboardingActivity::getPerformedBy).toList());
        // The overview feed never carries details (they may contain names or notes about a school).
        List<OnboardingViews.ActivityItem> items = recent.stream().map(a -> activityItem(a, names, false)).toList();
        return new OnboardingViews.Overview(total, Map.copyOf(byStatus), Map.copyOf(byStage), items);
    }

    // ================================================================== list

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Page<OnboardingViews.ListRow> search(OnboardingViews.SearchCriteria criteria, Pageable pageable) {
        if (criteria.statuses() != null && criteria.statuses().isEmpty()) {
            return Page.empty(pageable); // stage and status filters that exclude each other match nothing
        }
        Set<OnboardingStatus> statuses = criteria.statuses() == null
                ? EnumSet.allOf(OnboardingStatus.class) : criteria.statuses();
        OnboardingViews.PaymentFilter payment = criteria.payment() != null ? criteria.payment() : OnboardingViews.PaymentFilter.ANY;
        boolean showPlans = hasAuthority("SUBSCRIPTION_READ");
        boolean showPayments = hasAuthority("PAYMENT_READ");
        // Filters on data the caller may not see are ignored rather than leaking it through result counts.
        String plan = showPlans && criteria.planCode() != null ? criteria.planCode() : "";
        if (!showPayments) {
            payment = OnboardingViews.PaymentFilter.ANY;
        }

        Page<SchoolOnboarding> page = onboardingRepository.search(statuses,
                criteria.from() != null ? criteria.from() : Instant.EPOCH,
                criteria.to() != null ? criteria.to() : Instant.parse("9999-12-31T00:00:00Z"),
                criteria.search(), plan, payment.mode(), payment.status(), pageable);

        List<SchoolOnboarding> rows = page.getContent();
        Set<UUID> schoolIds = rows.stream().map(SchoolOnboarding::getSchool).filter(Objects::nonNull)
                .map(School::getId).collect(Collectors.toSet());
        Set<UUID> onboardingIds = rows.stream().map(SchoolOnboarding::getId).collect(Collectors.toSet());

        Map<UUID, SchoolContactResponse> contacts = schoolIds.isEmpty() ? Map.of()
                : contactRepository.findBySchoolIdInAndPrimaryContactTrue(schoolIds).stream()
                .map(SchoolContactResponse::fromEntity)
                .collect(Collectors.toMap(SchoolContactResponse::schoolId, Function.identity(), (a, b) -> a));
        Map<UUID, SchoolSubscription> latestSubscription = showPlans && !schoolIds.isEmpty()
                ? latestBy(subscriptionRepository.findBySchoolIdIn(schoolIds), SchoolSubscription::getSchoolId,
                SchoolSubscription::getCreatedAt) : Map.of();
        Map<UUID, PaymentTransaction> latestPayment = showPayments && !onboardingIds.isEmpty()
                ? latestBy(paymentRepository.findByOnboardingIdIn(onboardingIds), PaymentTransaction::getOnboardingId,
                PaymentTransaction::getCreatedAt) : Map.of();

        return page.map(o -> {
            School s = o.getSchool();
            UUID schoolId = s != null ? s.getId() : null;
            SchoolContactResponse contact = schoolId != null ? contacts.get(schoolId) : null;
            SchoolSubscription sub = schoolId != null ? latestSubscription.get(schoolId) : null;
            PaymentTransaction tx = latestPayment.get(o.getId());
            return new OnboardingViews.ListRow(o.getId(), o.getOnboardingCode(),
                    s != null ? s.getSchoolName() : null, s != null ? s.getSchoolCode() : null,
                    s != null ? s.getEmail() : null,
                    contact != null ? contact.fullName() : null, contact != null ? contact.email() : null,
                    o.getStatus(), OnboardingStage.of(o.getStatus()), o.getSource(),
                    o.getStartedAt(), o.getSubmittedAt(), o.getUpdatedAt(),
                    sub == null ? null : new OnboardingViews.PlanSummary(sub.getPlanCode(), sub.getBillingCycle(),
                            sub.getFinalAmount(), sub.getCurrency(), sub.getStatus()),
                    tx == null ? null : new OnboardingViews.PaymentSummary(tx.getTransactionCode(), tx.getStatus(),
                            tx.getPaymentProvider(), isSimulated(tx.getPaymentProvider())),
                    OnboardingViews.nextStep(o.getStatus()));
        });
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public List<String> planCodesInUse() {
        return hasAuthority("SUBSCRIPTION_READ") ? subscriptionRepository.findDistinctPlanCodes() : List.of();
    }

    // ================================================================== detail

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Optional<OnboardingViews.Detail> findByCode(String onboardingCode) {
        if (onboardingCode == null || onboardingCode.isBlank()) {
            return Optional.empty();
        }
        return onboardingRepository.findWithSchoolByOnboardingCode(onboardingCode).map(this::detail);
    }

    private OnboardingViews.Detail detail(SchoolOnboarding o) {
        School s = o.getSchool();
        UUID schoolId = s != null ? s.getId() : null;
        boolean showPlans = hasAuthority("SUBSCRIPTION_READ");
        boolean showPayments = hasAuthority("PAYMENT_READ");

        List<SchoolContactResponse> contacts = schoolId == null ? List.of()
                : contactRepository.findBySchoolId(schoolId).stream().map(SchoolContactResponse::fromEntity).toList();
        List<SchoolAddressResponse> addresses = schoolId == null ? List.of()
                : addressRepository.findBySchoolId(schoolId).stream().map(SchoolAddressResponse::fromEntity).toList();
        List<SchoolBoardAffiliationResponse> boards = schoolId == null ? List.of()
                : boardRepository.findBySchoolId(schoolId).stream().map(SchoolBoardAffiliationResponse::fromEntity).toList();
        List<SchoolDocumentResponse> documents = schoolId == null ? List.of()
                : documentRepository.findBySchoolId(schoolId).stream().map(SchoolDocumentResponse::fromEntity)
                .sorted(Comparator.comparing(SchoolDocumentResponse::documentName, Comparator.nullsLast(String::compareToIgnoreCase)))
                .toList();

        List<SchoolSubscription> subscriptions = schoolId == null ? List.of()
                : subscriptionRepository.findBySchoolIdOrderByCreatedAtDesc(schoolId);
        List<PaymentTransaction> payments = paymentRepository.findByOnboardingId(o.getId()).stream()
                .sorted(Comparator.comparing(PaymentTransaction::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
        Tenant tenant = schoolId == null ? null : tenantRepository.findBySchoolId(schoolId).orElse(null);
        TenantProvisioning record = tenant == null ? null : provisioningRepository.findByTenantId(tenant.getId()).orElse(null);
        List<PlatformUser> admins = schoolId == null ? List.of() : userRepository.findBySchoolId(schoolId).stream()
                .filter(u -> SCHOOL_ADMIN_ROLES.contains(u.getPlatformRole()))
                .sorted(Comparator.comparing(PlatformUser::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        List<OnboardingActivity> activity = activityRepository.findByOnboardingIdOrderByCreatedAtDesc(o.getId());

        // One look-up for every person named on the page: actors, document reviewers, payment confirmers.
        List<UUID> people = new ArrayList<>();
        activity.forEach(a -> people.add(a.getPerformedBy()));
        documents.forEach(d -> people.add(d.verifiedByUserId()));
        payments.forEach(p -> people.add(confirmedBy(p)));
        Map<UUID, String> names = names(people);

        boolean running = o.getStatus() == OnboardingStatus.PROVISIONING
                && ProvisioningRunCheck.running(o.getUpdatedAt(), record, Instant.now());
        boolean hasActiveAdmin = admins.stream().anyMatch(u -> u.getStatus() == UserStatus.ACTIVE);
        boolean hasOpenManual = payments.stream().anyMatch(OnboardingManagementServiceImpl::isOpenManual);
        boolean payable = !subscriptions.isEmpty() && subscriptions.getFirst().getFinalAmount() != null
                && subscriptions.getFirst().getFinalAmount().signum() > 0;
        OnboardingAction.Facts facts = new OnboardingAction.Facts(o.getStatus(), payable,
                hasOpenManual, running, hasActiveAdmin);

        Map<UUID, String> reviewerNames = new HashMap<>();
        documents.stream().map(SchoolDocumentResponse::verifiedByUserId).filter(Objects::nonNull)
                .forEach(id -> reviewerNames.put(id, names.getOrDefault(id, "Unknown user")));

        return new OnboardingViews.Detail(
                new OnboardingViews.Application(o.getId(), o.getOnboardingCode(), o.getStatus(),
                        OnboardingStage.of(o.getStatus()), o.getSource(), o.getCurrentStep(),
                        o.getCompletedSteps() == null ? List.of() : List.copyOf(o.getCompletedSteps()),
                        o.getRejectionReason(), o.getStartedAt(), o.getSubmittedAt(), o.getCompletedAt(),
                        o.getUpdatedAt(), OnboardingViews.nextStep(o.getStatus())),
                s == null ? null : new OnboardingViews.SchoolInfo(s.getId(), s.getSchoolCode(), s.getSchoolName(),
                        s.getLegalName(), s.getRegistrationNumber(), s.getBoard(), s.getSchoolType(), s.getEmail(),
                        s.getPhone(), s.getWebsite(), s.getStatus()),
                contacts, addresses, boards, documents, Map.copyOf(reviewerNames),
                showPlans, showPlans ? subscriptions.stream().map(OnboardingManagementServiceImpl::subscriptionView).toList() : List.of(),
                showPayments, showPayments ? payments.stream().map(p -> paymentView(p, names)).toList() : List.of(),
                provisioningView(tenant, record, running),
                admins.stream().map(u -> new OnboardingViews.AdminView(u.getUserCode(), u.getFullName(), u.getEmail(),
                        u.getPlatformRole(), u.getStatus(), u.getCreatedAt())).toList(),
                progress(o, activity, hasActiveAdmin),
                activity.stream().map(a -> activityItem(a, names, true)).toList(),
                facts, OnboardingAction.applicable(facts));
    }

    // ================================================================== actions

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public List<OnboardingViews.PlanOption> selectablePlans(UUID onboardingId) {
        SchoolOnboarding o = onboardingRepository.findById(onboardingId)
                .orElseThrow(() -> new ResourceNotFoundException("SchoolOnboarding", onboardingId));
        List<SubscriptionPlan> plans = new ArrayList<>(planRepository.findActivePublicPlans());
        if (o.getSchool() != null) {
            planRepository.findByIsCustomTrueAndTargetSchoolId(o.getSchool().getId()).stream()
                    .filter(p -> p.getStatus() == PlanStatus.ACTIVE)
                    .forEach(plans::add);
        }
        return plans.stream()
                .sorted(Comparator.comparing(SubscriptionPlan::isCustom).reversed()
                        .thenComparing(SubscriptionPlan::getBasePrice, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(SubscriptionPlan::getPlanCode))
                .map(p -> new OnboardingViews.PlanOption(p.getId(), p.getPlanCode(), p.getName(), p.getVersion(),
                        p.getBillingCycle(), p.getBasePrice(), p.getCurrency(), p.isCustom()))
                .toList();
    }

    @Override
    public WorkflowPaymentInitiateResponse requestManualPayment(UUID onboardingId, PaymentMethod method, String notes) {
        SchoolOnboarding o = onboardingRepository.findById(onboardingId)
                .orElseThrow(() -> new ResourceNotFoundException("SchoolOnboarding", onboardingId));
        if (o.getStatus() != OnboardingStatus.PLAN_SELECTED) {
            throw new InvalidStateTransitionException("SchoolOnboarding", o.getStatus().name(), OnboardingStatus.PAYMENT_PENDING.name());
        }
        if (method == null) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "Choose how the school will pay.");
        }
        SchoolSubscription subscription = o.getSchool() == null ? null
                : PaymentRules.currentSubscription(subscriptionRepository.findBySchoolIdOrderByCreatedAtDesc(o.getSchool().getId()))
                .orElse(null);
        if (subscription == null) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "Select a plan before requesting payment.");
        }
        if (subscription.getFinalAmount() == null || subscription.getFinalAmount().signum() <= 0) {
            // payment_transaction requires amount > 0; a free plan has nothing to collect.
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR,
                    "The selected plan has nothing to pay. Waive the payment instead.");
        }
        // One open manual payment per subscription snapshot: a repeated request returns the same transaction. After that
        // payment was cancelled or failed, a new request gets a new key, so a fresh payment instead of the closed one.
        WorkflowPaymentInitiateRequest request = new WorkflowPaymentInitiateRequest(PaymentProvider.MANUAL, method,
                PaymentRules.freshAttemptKey("ONB-MAN-" + subscription.getSubscriptionCode(), paymentRepository::findByIdempotencyKey),
                notes);
        return workflowService.initiatePayment(onboardingId, request);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager")
    public PaymentTransactionResponse confirmManualPayment(UUID onboardingId, PaymentMethod method, String reference,
                                                           String notes) {
        SchoolOnboarding o = onboardingRepository.findById(onboardingId)
                .orElseThrow(() -> new ResourceNotFoundException("SchoolOnboarding", onboardingId));
        if (o.getStatus() != OnboardingStatus.PAYMENT_PENDING) {
            // Includes a second confirmation after the first one completed the payment step.
            throw new InvalidStateTransitionException("SchoolOnboarding", o.getStatus().name(), OnboardingStatus.PAYMENT_COMPLETED.name());
        }
        // Only an open offline payment of this application's school for its current subscription can be confirmed;
        // the payment service checks the same links again before recording the money.
        UUID schoolId = o.getSchool() != null ? o.getSchool().getId() : null;
        UUID currentSubscriptionId = schoolId == null ? null
                : PaymentRules.currentSubscription(subscriptionRepository.findBySchoolIdOrderByCreatedAtDesc(schoolId))
                .map(SchoolSubscription::getId).orElse(null);
        PaymentTransaction open = paymentRepository.findByOnboardingId(onboardingId).stream()
                .filter(OnboardingManagementServiceImpl::isOpenManual)
                .filter(p -> schoolId != null && schoolId.equals(p.getSchoolId()))
                .filter(p -> currentSubscriptionId != null && currentSubscriptionId.equals(p.getSubscriptionId()))
                .max(Comparator.comparing(PaymentTransaction::getCreatedAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                .orElseThrow(() -> new BusinessException(ApiResponseCode.BUSINESS_ERROR,
                        "There is no open offline payment for this application. Request one first."));

        PaymentTransactionResponse confirmed = paymentService.confirmManualPayment(ManualPaymentConfirmRequest.builder()
                .transactionCode(open.getTransactionCode())
                .paymentMethod(method)
                .referenceNumber(reference)
                .notes(notes)
                .build());

        // The payment-completed event advanced the application inside this transaction. If it did not, the
        // payment must not be recorded on its own: fail, and roll both back.
        if (o.getStatus() != OnboardingStatus.PAYMENT_COMPLETED) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR,
                    "The payment could not be applied to this application. Nothing was changed.");
        }
        return confirmed;
    }

    @Override
    public WorkflowActivationResponse activate(UUID onboardingId, String notes) {
        SchoolOnboarding o = onboardingRepository.findById(onboardingId)
                .orElseThrow(() -> new ResourceNotFoundException("SchoolOnboarding", onboardingId));
        if (o.getStatus() != OnboardingStatus.PROVISIONED) {
            throw new InvalidStateTransitionException("SchoolOnboarding", o.getStatus().name(), OnboardingStatus.ACTIVE.name());
        }
        boolean hasAdmin = o.getSchool() != null && userRepository.findBySchoolId(o.getSchool().getId()).stream()
                .anyMatch(u -> SCHOOL_ADMIN_ROLES.contains(u.getPlatformRole()) && u.getStatus() == UserStatus.ACTIVE);
        if (!hasAdmin) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR,
                    "Create the school administrator before activating the school.");
        }
        return workflowService.activateSchool(onboardingId, new WorkflowActivateRequest(null, notes));
    }

    // ================================================================== helpers

    private static boolean isOpenManual(PaymentTransaction p) {
        return p.getPaymentProvider() == PaymentProvider.MANUAL
                && (p.getStatus() == PaymentStatus.INITIATED || p.getStatus() == PaymentStatus.PENDING);
    }

    /** Razorpay, Cashfree and the other gateway integrations are simulated; only MANUAL is real money. */
    static boolean isSimulated(PaymentProvider provider) {
        return provider != null && provider != PaymentProvider.MANUAL;
    }

    private static UUID confirmedBy(PaymentTransaction p) {
        if (p.getPaymentProvider() != PaymentProvider.MANUAL || p.getRawCallback() == null) {
            return null;
        }
        Object value = p.getRawCallback().get("confirmedBy");
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(String.valueOf(value));
        } catch (IllegalArgumentException notAUser) {
            return null;
        }
    }

    private static OnboardingViews.SubscriptionView subscriptionView(SchoolSubscription s) {
        return new OnboardingViews.SubscriptionView(s.getSubscriptionCode(), s.getPlanCode(), s.getPlanVersion(),
                s.getBillingCycle(), s.getBaseAmount(), s.getDiscountAmount(), s.getTaxAmount(), s.getFinalAmount(),
                s.getCurrency(), s.getStatus(), s.getStartDate(), s.getEndDate(), s.getCreatedAt());
    }

    private static OnboardingViews.PaymentView paymentView(PaymentTransaction p, Map<UUID, String> names) {
        boolean manual = p.getPaymentProvider() == PaymentProvider.MANUAL;
        UUID confirmer = confirmedBy(p);
        // For a manual payment the provider transaction id is the reference (UTR / cheque no.) staff entered.
        return new OnboardingViews.PaymentView(p.getTransactionCode(), p.getAmount(), p.getCurrency(), p.getStatus(),
                p.getPaymentProvider(), p.getPaymentMethod(), p.getProviderTransactionId(), manual,
                isSimulated(p.getPaymentProvider()),
                confirmer == null ? null : names.getOrDefault(confirmer, "Unknown user"),
                p.getInitiatedAt(), p.getCompletedAt());
    }

    private static OnboardingViews.Provisioning provisioningView(Tenant tenant, TenantProvisioning record, boolean running) {
        if (tenant == null) {
            return new OnboardingViews.Provisioning(false, null, null, null, null, null, null, null, null, null,
                    null, false, false);
        }
        return new OnboardingViews.Provisioning(true, tenant.getTenantCode(), tenant.getStatus(), tenant.getProvisionedAt(),
                record != null ? record.getProvisioningCode() : null,
                record != null ? record.getStatus() : null,
                record != null ? record.getCurrentStep() : null,
                record != null ? record.getLastCompletedStep() : null,
                record != null ? record.getAttemptCount() : null,
                record != null ? record.getStartedAt() : null,
                record != null ? record.getCompletedAt() : null,
                running, record != null && record.isCompleted());
    }

    /** How far each status has come along the main path (rejected / cancelled use the status they left). */
    private static int rank(OnboardingStatus status) {
        if (status == null) {
            return 0;
        }
        return switch (status) {
            case DRAFT, REJECTED, CANCELLED -> 0;
            case SUBMITTED, VERIFICATION_PENDING -> 1;
            case VERIFIED -> 2;
            case PLAN_SELECTED, PAYMENT_PENDING -> 3;
            case PAYMENT_COMPLETED, PAYMENT_WAIVED, APPROVAL_PENDING -> 4;
            case APPROVED, PROVISIONING, PROVISIONING_FAILED, FAILED -> 5;
            case PROVISIONED -> 6;
            case ACTIVE -> 8;
        };
    }

    private static final List<String[]> PROGRESS = List.of(
            new String[]{"submitted", "Submitted"},
            new String[]{"verified", "Verified"},
            new String[]{"plan", "Plan selected"},
            new String[]{"payment", "Payment settled"},
            new String[]{"approved", "Approved"},
            new String[]{"provisioned", "Tenant provisioned"},
            new String[]{"admin", "Administrator created"},
            new String[]{"active", "Active"});

    static List<OnboardingViews.ProgressStep> progress(SchoolOnboarding o, List<OnboardingActivity> activity,
                                                       boolean hasAdmin) {
        OnboardingStatus status = o.getStatus();
        boolean ended = status == OnboardingStatus.REJECTED || status == OnboardingStatus.CANCELLED;
        boolean failed = status == OnboardingStatus.PROVISIONING_FAILED || status == OnboardingStatus.FAILED;
        int reached = rank(status);
        if (ended) {
            // The audit trail says which status the application was rejected or cancelled from.
            reached = activity.stream().filter(a -> status.name().equals(a.getNewStatus()))
                    .map(OnboardingActivity::getPreviousStatus).filter(Objects::nonNull).findFirst()
                    .map(prev -> {
                        try {
                            return rank(OnboardingStatus.valueOf(prev));
                        } catch (IllegalArgumentException unknown) {
                            return 0;
                        }
                    }).orElse(0);
        }
        List<OnboardingViews.ProgressStep> steps = new ArrayList<>();
        boolean currentAssigned = false;
        for (int i = 0; i < PROGRESS.size(); i++) {
            String key = PROGRESS.get(i)[0];
            // Thresholds of rank(): submitted 1 ... provisioned 6, active 8. The administrator step is done
            // once an administrator exists (between provisioning and activation).
            boolean done = "admin".equals(key) ? (hasAdmin || reached >= 8)
                    : "active".equals(key) ? reached >= 8 : reached >= i + 1;
            String state;
            if (done) {
                state = "done";
            } else if (!currentAssigned) {
                state = ended || (failed && "provisioned".equals(key)) ? "failed" : "current";
                currentAssigned = true;
            } else {
                state = "upcoming";
            }
            steps.add(new OnboardingViews.ProgressStep(key, PROGRESS.get(i)[1], state));
        }
        return List.copyOf(steps);
    }

    private OnboardingViews.ActivityItem activityItem(OnboardingActivity a, Map<UUID, String> names, boolean withDetails) {
        SchoolOnboarding o = a.getOnboarding();
        String actor = a.getPerformedBy() == null ? null : names.getOrDefault(a.getPerformedBy(), "Unknown user");
        Map<String, String> details = new LinkedHashMap<>();
        if (withDetails && a.getMetadata() != null) {
            for (String key : SAFE_DETAIL_KEYS) {
                Object value = a.getMetadata().get(key);
                if (value != null && !String.valueOf(value).isBlank()) {
                    String text = String.valueOf(value);
                    details.put(key, text.length() > 500 ? text.substring(0, 500) + "…" : text);
                }
            }
        }
        return new OnboardingViews.ActivityItem(o != null ? o.getOnboardingCode() : null,
                o != null && o.getSchool() != null ? o.getSchool().getSchoolName() : null,
                a.getAction(), a.getPreviousStatus(), a.getNewStatus(), actor, a.getPerformedByType(),
                a.getCreatedAt(), Map.copyOf(details));
    }

    /** Display names of the given users, in one query. */
    private Map<UUID, String> names(Collection<UUID> ids) {
        Set<UUID> wanted = new HashSet<>();
        ids.stream().filter(Objects::nonNull).forEach(wanted::add);
        if (wanted.isEmpty()) {
            return Map.of();
        }
        Map<UUID, String> names = new HashMap<>();
        userRepository.findAllById(wanted).forEach(u -> names.put(u.getId(), u.getFullName()));
        return names;
    }

    private static <T> Map<UUID, T> latestBy(List<T> items, Function<T, UUID> key, Function<T, Instant> createdAt) {
        Map<UUID, T> latest = new HashMap<>();
        for (T item : items) {
            UUID k = key.apply(item);
            if (k == null) {
                continue;
            }
            T current = latest.get(k);
            Instant at = createdAt.apply(item);
            if (current == null || (at != null && (createdAt.apply(current) == null || at.isAfter(createdAt.apply(current))))) {
                latest.put(k, item);
            }
        }
        return latest;
    }

    private static boolean hasAuthority(String code) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getAuthorities() == null) {
            return false;
        }
        for (GrantedAuthority authority : auth.getAuthorities()) {
            if (code.equals(authority.getAuthority())) {
                return true;
            }
        }
        return false;
    }
}
