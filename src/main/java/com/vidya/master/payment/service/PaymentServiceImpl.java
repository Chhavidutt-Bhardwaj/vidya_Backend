package com.vidya.master.payment.service;

import com.vidya.common.api.ApiResponseCode;
import com.vidya.common.api.PagedApiResponse;
import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.common.util.CodeGenerator;
import com.vidya.master.audit.service.AdminAuditService;
import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.onboarding.entity.SchoolOnboarding;
import com.vidya.master.onboarding.repository.SchoolOnboardingRepository;
import com.vidya.master.payment.dto.InitiatePaymentRequest;
import com.vidya.master.payment.dto.InitiatePaymentResponse;
import com.vidya.master.payment.dto.ManualPaymentConfirmRequest;
import com.vidya.master.payment.dto.PaymentRefundRequest;
import com.vidya.master.payment.dto.PaymentRefundResponse;
import com.vidya.master.payment.dto.PaymentTransactionResponse;
import com.vidya.master.payment.dto.VerifyPaymentRequest;
import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.payment.entity.PaymentTransaction;
import com.vidya.master.payment.gateway.PaymentGatewayProvider;
import com.vidya.master.payment.gateway.PaymentGatewayRegistry;
import com.vidya.master.payment.gateway.model.CreateOrderResult;
import com.vidya.master.payment.gateway.model.GatewayRefundRequest;
import com.vidya.master.payment.gateway.model.PaymentOrderRequest;
import com.vidya.master.payment.gateway.model.PaymentRefundResult;
import com.vidya.master.payment.gateway.model.PaymentVerificationRequest;
import com.vidya.master.payment.gateway.model.PaymentVerificationResult;
import com.vidya.master.payment.gateway.model.WebhookProcessingResult;
import com.vidya.master.payment.mapper.PaymentMapper;
import com.vidya.master.payment.repository.PaymentLocks;
import com.vidya.master.payment.repository.PaymentTransactionRepository;
import com.vidya.master.school.repository.SchoolRepository;
import com.vidya.master.subscription.entity.SchoolSubscription;
import com.vidya.master.subscription.repository.SchoolSubscriptionRepository;
import com.vidya.master.workflow.event.PaymentCancelledEvent;
import com.vidya.master.workflow.event.PaymentCompletedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Platform payments (master database). Every path that creates or changes a payment goes through this service:
 * <ul>
 *   <li><b>Amounts</b> come from the linked subscription, never from the caller.</li>
 *   <li><b>Links</b> (school, subscription, onboarding application) are checked to belong together.</li>
 *   <li><b>Status changes</b> follow {@link PaymentTransaction#canTransitionTo}; closed payments never reopen.</li>
 *   <li><b>Provider data</b> is accepted only when authenticated and when its amount and currency match.</li>
 *   <li><b>Every accepted change</b> is written to {@code audit_log} in the same transaction.</li>
 *   <li><b>Concurrency</b>: a change locks the payment's subscription, then the payment ({@link PaymentLocks}), and
 *       re-reads them, so changes to one subscription's payments run one at a time and at most one of its payments can
 *       become SUCCESS.</li>
 * </ul>
 * The Razorpay and Cashfree gateways are simulated: they create no real orders or refunds.
 */
@Slf4j
@Service
public class PaymentServiceImpl implements PaymentService {

    static final String AUDIT_ENTITY = "PAYMENT_TRANSACTION";
    /** Audit source of a gateway success that was recorded but not applied. */
    static final String IGNORED_EVENT_SOURCE = "IGNORED_GATEWAY_EVENT";
    /** Outcome (and audit event) of an authenticated gateway event that reports no payment status. */
    static final String UNSUPPORTED_EVENT = "UNSUPPORTED_EVENT";
    /** Longest provider event name kept in the audit trail. */
    static final int PROVIDER_EVENT_MAX = 100;

    /** Unique constraints of payment_transaction (V15) that a request can legitimately run into. */
    private static final String UQ_IDEMPOTENCY_KEY = "uq_payment_idempotency_key";
    private static final String UQ_PROVIDER_TXN = "uq_payment_provider_txn";
    private static final String UQ_TRANSACTION_CODE = "uq_payment_transaction_code";

    private final PaymentTransactionRepository paymentTransactionRepository;
    private final SchoolRepository schoolRepository;
    private final SchoolSubscriptionRepository subscriptionRepository;
    private final SchoolOnboardingRepository onboardingRepository;
    private final PaymentGatewayRegistry gatewayRegistry;
    private final PaymentMapper paymentMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final AdminAuditService auditService;
    private final PaymentLocks locks;

    @Autowired
    public PaymentServiceImpl(PaymentTransactionRepository paymentTransactionRepository,
                              SchoolRepository schoolRepository,
                              SchoolSubscriptionRepository subscriptionRepository,
                              SchoolOnboardingRepository onboardingRepository,
                              PaymentGatewayRegistry gatewayRegistry,
                              PaymentMapper paymentMapper,
                              ApplicationEventPublisher eventPublisher,
                              AdminAuditService auditService,
                              PaymentLocks locks) {
        this.paymentTransactionRepository = paymentTransactionRepository;
        this.schoolRepository = schoolRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.onboardingRepository = onboardingRepository;
        this.gatewayRegistry = gatewayRegistry;
        this.paymentMapper = paymentMapper;
        this.eventPublisher = eventPublisher;
        this.auditService = Objects.requireNonNull(auditService, "auditService");
        this.locks = Objects.requireNonNull(locks, "locks");
    }

    // ------------------------------------------------------------------ initiation (D2, D11)

    @Override
    @Transactional(transactionManager = "masterTransactionManager")
    public InitiatePaymentResponse initiatePayment(InitiatePaymentRequest request) {
        log.info("Initiating payment for school: {}, subscription: {}, onboarding: {}, provider: {}",
                request.getSchoolId(), request.getSubscriptionId(), request.getOnboardingId(), request.getPaymentProvider());

        if (request.getSchoolId() == null || !schoolRepository.existsById(request.getSchoolId())) {
            throw new ResourceNotFoundException("School", request.getSchoolId());
        }
        if (request.getPaymentProvider() == null) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "Choose a payment provider.");
        }

        // 1. Idempotency: a retry of the same attempt returns the payment already created for it. The key must
        //    belong to the same school, subscription, application and provider, and any amount sent must match.
        Optional<PaymentTransaction> existingOpt = paymentTransactionRepository.findByIdempotencyKey(request.getIdempotencyKey());
        if (existingOpt.isPresent()) {
            PaymentTransaction existing = existingOpt.get();
            if (!sameAttempt(existing, request)) {
                throw new DuplicateResourceException("PaymentTransaction", "idempotencyKey", request.getIdempotencyKey());
            }
            log.info("Idempotent payment initiation hit for transaction: {}", existing.getTransactionCode());
            return paymentMapper.toInitiateResponse(existing, null);
        }

        // 2. The amount and currency come from the school's current subscription, never from the request.
        SchoolSubscription subscription = requirePayableLink(request.getSchoolId(), request.getSubscriptionId(),
                request.getOnboardingId());
        BigDecimal amount = subscription.getFinalAmount();
        String currency = normalizedCurrency(subscription.getCurrency());
        if (request.getAmount() != null && !PaymentRules.sameAmount(request.getAmount(), amount)) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "The payment amount is set by subscription "
                    + subscription.getSubscriptionCode() + " (" + money(currency, amount) + "); the amount sent does not match it.");
        }
        if (request.getCurrency() != null && !request.getCurrency().isBlank()
                && !PaymentRules.sameCurrency(request.getCurrency(), currency)) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "The payment currency is set by subscription "
                    + subscription.getSubscriptionCode() + " (" + currency + "); the currency sent does not match it.");
        }
        if (paymentTransactionRepository.existsBySubscriptionIdAndStatus(subscription.getId(), PaymentStatus.SUCCESS)) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR,
                    "Subscription " + subscription.getSubscriptionCode() + " has already been paid.");
        }

        // 3. Create the transaction record (flushed now, so a concurrent duplicate surfaces as a 409 here).
        PaymentTransaction tx = new PaymentTransaction(
                CodeGenerator.transactionCode(),
                request.getSchoolId(),
                subscription.getId(),
                request.getOnboardingId(),
                amount,
                currency,
                request.getPaymentProvider(),
                request.getIdempotencyKey(),
                request.getPaymentMethod()
        );
        PaymentTransaction savedTx = saveAndFlush(tx);

        // 4. Delegate order creation to the provider (simulated for Razorpay and Cashfree)
        PaymentGatewayProvider gateway = gatewayRegistry.getGateway(request.getPaymentProvider());
        PaymentOrderRequest orderRequest = PaymentOrderRequest.builder()
                .transactionCode(savedTx.getTransactionCode())
                .amount(savedTx.getAmount())
                .currency(savedTx.getCurrency())
                .customerName(request.getCustomerName())
                .customerEmail(request.getCustomerEmail())
                .customerPhone(request.getCustomerPhone())
                .notes(request.getNotes())
                .build();
        CreateOrderResult orderResult = gateway.createOrder(orderRequest);

        savedTx.setProviderOrderId(orderResult.getProviderOrderId());
        savedTx = saveAndFlush(savedTx);

        auditService.record(AUDIT_ENTITY, savedTx.getId(), AdminAuditService.Action.CREATE, null,
                AdminAuditService.values(
                        "transactionCode", savedTx.getTransactionCode(),
                        "status", savedTx.getStatus(),
                        "amount", savedTx.getAmount().toPlainString(),
                        "currency", savedTx.getCurrency(),
                        "provider", savedTx.getPaymentProvider(),
                        "schoolId", savedTx.getSchoolId(),
                        "subscriptionId", savedTx.getSubscriptionId(),
                        "onboardingId", savedTx.getOnboardingId()));

        log.info("Payment initiated successfully. Code: {}, ProviderOrderId: {}",
                savedTx.getTransactionCode(), savedTx.getProviderOrderId());
        return paymentMapper.toInitiateResponse(savedTx, orderResult);
    }

    /** Whether an existing payment was created by the same attempt as {@code request}. */
    private static boolean sameAttempt(PaymentTransaction existing, InitiatePaymentRequest request) {
        return Objects.equals(existing.getSchoolId(), request.getSchoolId())
                && Objects.equals(existing.getSubscriptionId(), request.getSubscriptionId())
                && Objects.equals(existing.getOnboardingId(), request.getOnboardingId())
                && existing.getPaymentProvider() == request.getPaymentProvider()
                && (request.getAmount() == null || PaymentRules.sameAmount(existing.getAmount(), request.getAmount()))
                && (request.getCurrency() == null || request.getCurrency().isBlank()
                    || PaymentRules.sameCurrency(existing.getCurrency(), request.getCurrency()));
    }

    /**
     * Checks that a payment for {@code schoolId} may be linked to the subscription and onboarding application, and
     * returns the subscription. The subscription must be the school's current one with something to pay; the
     * application, when given, must be the same school's and be awaiting payment.
     */
    private SchoolSubscription requirePayableLink(UUID schoolId, UUID subscriptionId, UUID onboardingId) {
        if (subscriptionId == null) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR,
                    "A payment must be linked to a subscription; its amount comes from the subscription.");
        }
        SchoolSubscription subscription = subscriptionRepository.findById(subscriptionId)
                .orElseThrow(() -> new ResourceNotFoundException("SchoolSubscription", subscriptionId));
        if (!Objects.equals(subscription.getSchoolId(), schoolId)) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "The subscription does not belong to this school.");
        }
        Optional<SchoolSubscription> current = PaymentRules.currentSubscription(
                subscriptionRepository.findBySchoolIdOrderByCreatedAtDesc(schoolId));
        if (current.isEmpty() || !current.get().getId().equals(subscription.getId())) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "Subscription " + subscription.getSubscriptionCode()
                    + " is " + subscription.getStatus() + " and is not the school's current subscription; it cannot be paid.");
        }
        if (subscription.getFinalAmount() == null || subscription.getFinalAmount().signum() <= 0) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR,
                    "Subscription " + subscription.getSubscriptionCode() + " has nothing to pay.");
        }
        if (onboardingId != null) {
            SchoolOnboarding onboarding = onboardingRepository.findById(onboardingId)
                    .orElseThrow(() -> new ResourceNotFoundException("SchoolOnboarding", onboardingId));
            if (onboarding.getSchool() == null || !Objects.equals(onboarding.getSchool().getId(), schoolId)) {
                throw new BusinessException(ApiResponseCode.BUSINESS_ERROR,
                        "The onboarding application does not belong to this school.");
            }
            if (!PaymentRules.AWAITING_PAYMENT.contains(onboarding.getStatus())) {
                throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "Onboarding application "
                        + onboarding.getOnboardingCode() + " is " + onboarding.getStatus() + "; it is not awaiting payment.");
            }
        }
        return subscription;
    }

    // ------------------------------------------------------------------ client verification (D1, D4)

    @Override
    @Transactional(transactionManager = "masterTransactionManager")
    public PaymentTransactionResponse verifyPayment(VerifyPaymentRequest request) {
        log.info("Verifying payment for transaction code: {}", request.getTransactionCode());

        PaymentTransaction tx = paymentTransactionRepository.findByTransactionCode(request.getTransactionCode())
                .orElseThrow(() -> new ResourceNotFoundException("PaymentTransaction", request.getTransactionCode()));
        lockForChange(tx);

        if (tx.getStatus() == PaymentStatus.SUCCESS) {
            // Already settled: nothing changes and the completion event is not published again.
            log.info("Transaction {} is already marked as SUCCESS", tx.getTransactionCode());
            return paymentMapper.toResponse(tx);
        }
        // Offline payments are settled only via manual confirmation (PAYMENT_MANUAL_CONFIRM), never via client verify.
        if (tx.getPaymentProvider() == PaymentProvider.MANUAL) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR,
                    "Manual payments cannot be verified by the client; they must be confirmed by authorized staff");
        }
        if (!tx.canTransitionTo(PaymentStatus.SUCCESS)) {
            throw new InvalidStateTransitionException("PaymentTransaction", tx.getStatus().name(), PaymentStatus.SUCCESS.name());
        }
        // The signature binds order|payment ids, so the order must be the one created for this transaction.
        if (request.getProviderOrderId() != null && tx.getProviderOrderId() != null
                && !request.getProviderOrderId().equals(tx.getProviderOrderId())) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "Provider order id does not match this transaction");
        }

        PaymentGatewayProvider gateway = gatewayRegistry.getGateway(tx.getPaymentProvider());
        PaymentVerificationResult result = gateway.verifyPayment(PaymentVerificationRequest.builder()
                .transactionCode(tx.getTransactionCode())
                .providerPaymentId(request.getProviderPaymentId())
                .providerOrderId(tx.getProviderOrderId() != null ? tx.getProviderOrderId() : request.getProviderOrderId())
                .providerSignature(request.getProviderSignature())
                .rawPayload(request.getRawPayload())
                .build());

        // An unverified client callback proves nothing, so it changes nothing (no FAILED either): the payment stays
        // open until an authenticated result arrives.
        if (!result.isSuccessful()) {
            log.warn("Payment verification refused for transaction: {}, reason: {}", tx.getTransactionCode(), result.getFailureReason());
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR,
                    "The payment could not be verified: " + Objects.requireNonNullElse(result.getFailureReason(), "verification failed"));
        }
        String mismatch = amountMismatch(tx, result.getAmount(), result.getCurrency(), false);
        if (mismatch != null) {
            log.warn("Payment verification for {} refused: {}", tx.getTransactionCode(), mismatch);
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "The payment could not be verified: " + mismatch);
        }
        requireNoOtherSuccess(tx);

        PaymentStatus from = tx.getStatus();
        tx.markSuccess(result.getProviderTransactionId(), result.getPaymentMethod(), result.getRawResponse());
        PaymentTransaction updated = saveAndFlush(tx);
        auditStatusChange(updated, from, "GATEWAY_VERIFY", null);
        publishPaymentCompletedEvent(updated);
        log.info("Payment verified successfully for transaction: {}", tx.getTransactionCode());
        return paymentMapper.toResponse(updated);
    }

    // ------------------------------------------------------------------ manual confirmation (D2)

    @Override
    @Transactional(transactionManager = "masterTransactionManager")
    public PaymentTransactionResponse confirmManualPayment(ManualPaymentConfirmRequest request) {
        log.info("Confirming manual payment for transaction code: {}", request.getTransactionCode());
        PaymentTransaction tx = paymentTransactionRepository.findByTransactionCode(request.getTransactionCode())
                .orElseThrow(() -> new ResourceNotFoundException("PaymentTransaction", request.getTransactionCode()));
        return confirm(tx, null, false, request.getPaymentMethod(), request.getReferenceNumber(), request.getNotes());
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager")
    public PaymentTransactionResponse confirmManualPayment(UUID paymentId, PaymentStatus expectedStatus, PaymentMethod method,
                                                           String reference, String notes) {
        requirePageState(expectedStatus);
        if (method == null) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "Choose how the money was paid.");
        }
        String cleanReference = requiredText(reference, PaymentRules.REFERENCE_MAX,
                "Enter the bank reference, UTR or cheque number.", "The reference");
        String cleanNotes = optionalText(notes, PaymentRules.NOTES_MAX, "The notes");
        PaymentTransaction tx = paymentTransactionRepository.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("PaymentTransaction", paymentId));
        log.info("Platform confirmation of manual payment {}", tx.getTransactionCode());
        return confirm(tx, expectedStatus, true, method, cleanReference, cleanNotes);
    }

    /**
     * Records the money of a manual payment as received, after locking its subscription and the payment. A payment that
     * is already SUCCESS is returned unchanged (no second event) when no page state was given. {@code platform} adds
     * the rules of the payment page: a linked application must be awaiting payment and must advance with it.
     */
    private PaymentTransactionResponse confirm(PaymentTransaction tx, PaymentStatus expectedStatus, boolean platform,
                                               PaymentMethod method, String reference, String notes) {
        lockForChange(tx);
        requireExpected(tx, expectedStatus);
        if (tx.getPaymentProvider() != PaymentProvider.MANUAL) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "Only manual payment transactions can be confirmed via this endpoint");
        }
        if (tx.getStatus() == PaymentStatus.SUCCESS) {
            log.info("Manual transaction {} is already SUCCESS", tx.getTransactionCode());
            return paymentMapper.toResponse(tx);
        }
        // A cancelled, refunded or failed transaction is closed: confirming it would record money as received
        // against a transaction that was settled otherwise. A new payment must be requested instead.
        if (!tx.canTransitionTo(PaymentStatus.SUCCESS)) {
            throw new InvalidStateTransitionException("PaymentTransaction", tx.getStatus().name(), PaymentStatus.SUCCESS.name());
        }
        requireConfirmable(tx, platform);

        Map<String, Object> callbackMap = new LinkedHashMap<>();
        callbackMap.put("referenceNumber", reference);
        // The confirmer is the authenticated user; request.confirmedBy is ignored (deprecated).
        callbackMap.put("confirmedBy", com.vidya.common.util.SecurityUtils.getCurrentUserId()
                .map(UUID::toString).orElse("UNAUTHENTICATED"));
        callbackMap.put("notes", notes);
        callbackMap.put("confirmedAt", Instant.now().toString());

        PaymentStatus from = tx.getStatus();
        tx.markSuccess(reference, method, callbackMap);
        PaymentTransaction saved = saveAndFlush(tx);
        auditStatusChange(saved, from, "MANUAL_CONFIRMATION", null, "reference", reference);
        publishPaymentCompletedEvent(saved);

        if (platform && saved.getOnboardingId() != null) {
            // The completion event advanced the application in this transaction; if it did not, record nothing.
            OnboardingStatus now = onboardingRepository.findById(saved.getOnboardingId()).map(SchoolOnboarding::getStatus).orElse(null);
            if (now != OnboardingStatus.PAYMENT_COMPLETED) {
                throw new BusinessException(ApiResponseCode.BUSINESS_ERROR,
                        "The payment could not be applied to its onboarding application, so nothing was recorded.");
            }
        }
        log.info("Manual payment transaction {} confirmed successfully", tx.getTransactionCode());
        return paymentMapper.toResponse(saved);
    }

    /**
     * Staff confirm money against what the payment is for: its links must still hold, its amount must be the
     * subscription's, and no other payment may already have paid the subscription. Payments recorded before payments
     * were linked to subscriptions keep their school only. With {@code platform}, a linked application must be
     * PAYMENT_PENDING (so the confirmation completes its payment step).
     */
    private void requireConfirmable(PaymentTransaction tx, boolean platform) {
        if (tx.getSubscriptionId() != null || tx.getOnboardingId() != null) {
            SchoolSubscription subscription = requirePayableLink(tx.getSchoolId(), tx.getSubscriptionId(), tx.getOnboardingId());
            if (!PaymentRules.sameAmount(tx.getAmount(), subscription.getFinalAmount())
                    || !PaymentRules.sameCurrency(tx.getCurrency(), normalizedCurrency(subscription.getCurrency()))) {
                throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "Payment " + tx.getTransactionCode()
                        + " is for " + money(tx.getCurrency(), tx.getAmount()) + " but subscription "
                        + subscription.getSubscriptionCode() + " costs "
                        + money(subscription.getCurrency(), subscription.getFinalAmount()) + ". Request a new payment.");
            }
        }
        if (platform && tx.getOnboardingId() != null) {
            OnboardingStatus status = onboardingRepository.findById(tx.getOnboardingId()).map(SchoolOnboarding::getStatus).orElse(null);
            if (status != OnboardingStatus.PAYMENT_PENDING) {
                throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "The onboarding application of this payment is "
                        + (status == null ? "missing" : status.name().toLowerCase(Locale.ROOT).replace('_', ' '))
                        + ", not awaiting payment, so the payment cannot be confirmed here.");
            }
        }
        requireNoOtherSuccess(tx);
    }

    // ------------------------------------------------------------------ webhooks (D3, D4)

    @Override
    @Transactional(transactionManager = "masterTransactionManager")
    public WebhookProcessingResult processWebhook(PaymentProvider provider, String payload, Map<String, String> headers) {
        log.info("Processing webhook for provider: {}", provider);
        PaymentGatewayProvider gateway = gatewayRegistry.getGateway(provider);
        WebhookProcessingResult result = gateway.processWebhook(payload, headers);

        // Not authenticated (signature) or not parseable: nothing is looked up or changed.
        if (!result.isHandled()) {
            log.warn("Webhook was not handled by provider: {}, reason: {}", provider, result.getFailureReason());
            return result;
        }

        Optional<PaymentTransaction> txOpt = findWebhookTransaction(result);
        if (txOpt.isEmpty()) {
            log.warn("Authenticated {} webhook matches no payment (order {}, payment {})",
                    provider, result.getProviderOrderId(), result.getProviderTransactionId());
            return result.toBuilder().outcome("NOT_FOUND").build();
        }
        PaymentTransaction tx = txOpt.get();
        if (tx.getPaymentProvider() != provider) {
            log.warn("{} webhook refers to {} payment {}; ignored", provider, tx.getPaymentProvider(), tx.getTransactionCode());
            return result.toBuilder().outcome("PROVIDER_MISMATCH").build();
        }
        return result.toBuilder().outcome(applyWebhook(tx, result)).build();
    }

    private Optional<PaymentTransaction> findWebhookTransaction(WebhookProcessingResult result) {
        Optional<PaymentTransaction> tx = Optional.empty();
        if (result.getTransactionCode() != null) {
            tx = paymentTransactionRepository.findByTransactionCode(result.getTransactionCode());
        }
        if (tx.isEmpty() && result.getProviderOrderId() != null) {
            tx = paymentTransactionRepository.findByProviderOrderId(result.getProviderOrderId());
        }
        if (tx.isEmpty() && result.getProviderTransactionId() != null) {
            tx = paymentTransactionRepository.findByProviderTransactionId(result.getProviderTransactionId());
        }
        return tx;
    }

    /**
     * Applies an authenticated provider event. Only open (INITIATED/PENDING) payments move; a repeated event, or one
     * for a payment that is already closed (refunded, cancelled, failed), changes nothing and fires no event. A success
     * for a cancelled or failed payment, a success whose amount or currency does not match, and a success for a
     * subscription another payment has already paid change nothing either but are recorded once in the audit trail (money
     * may have been captured at the provider and needs reconciling). An event that reports no payment status (unknown or
     * unsupported) never changes the payment and is recorded once as well.
     */
    private String applyWebhook(PaymentTransaction tx, WebhookProcessingResult result) {
        PaymentStatus target = result.getStatus();
        if (target == null) {
            // B5: an event that reports no payment status (unknown or unsupported) never moves the payment. It is recorded
            // once as an ignored event, because the payment it names could be identified.
            lockForChange(tx);
            log.info("Unsupported {} event for transaction {}; nothing changed", tx.getPaymentProvider(), tx.getTransactionCode());
            recordIgnoredEvent(tx, result, UNSUPPORTED_EVENT, UNSUPPORTED_EVENT,
                    "The gateway sent an event that does not report a payment status. Nothing was changed.");
            return UNSUPPORTED_EVENT;
        }
        lockForChange(tx);
        PaymentStatus from = tx.getStatus();
        if (target == from) {
            log.info("Repeated {} webhook for transaction {}; nothing changed", target, tx.getTransactionCode());
            return "DUPLICATE";
        }
        if (!tx.canTransitionTo(target)) {
            log.warn("Webhook {} -> {} for transaction {} is not allowed; nothing changed", from, target, tx.getTransactionCode());
            if (target == PaymentStatus.SUCCESS && from == PaymentStatus.CANCELLED) {
                recordIgnoredSuccess(tx, result, "IGNORED_TRANSITION",
                        "A gateway success arrived after the payment was cancelled. Nothing was changed; reconcile it with the gateway.");
            } else if (target == PaymentStatus.SUCCESS && from == PaymentStatus.FAILED) {
                // B1: a success after the payment was recorded as failed; the payment stays FAILED.
                recordIgnoredSuccess(tx, result, "IGNORED_TRANSITION",
                        "A gateway success arrived after the payment was recorded as failed. Nothing was changed; reconcile it with the gateway.");
            }
            return "IGNORED_TRANSITION";
        }
        switch (target) {
            case SUCCESS -> {
                String mismatch = amountMismatch(tx, result.getAmount(), result.getCurrency(), true);
                if (mismatch != null) {
                    log.warn("Webhook success for {} refused: {}", tx.getTransactionCode(), mismatch);
                    // B2: the refused success is recorded; the payment keeps its status.
                    recordIgnoredSuccess(tx, result, "AMOUNT_MISMATCH", "A gateway success was refused because " + mismatch
                            + ". Nothing was changed; reconcile it with the gateway.");
                    return "AMOUNT_MISMATCH";
                }
                if (otherSuccess(tx)) {
                    log.warn("Webhook success for {} refused: subscription {} is already paid by another payment",
                            tx.getTransactionCode(), tx.getSubscriptionId());
                    recordIgnoredSuccess(tx, result, "SUBSCRIPTION_ALREADY_PAID", "A gateway success arrived for a subscription "
                            + "that another payment has already paid. Nothing was changed; reconcile it with the gateway.");
                    return "SUBSCRIPTION_ALREADY_PAID";
                }
                tx.markSuccess(result.getProviderTransactionId(), result.getPaymentMethod(), result.getRawPayload());
                PaymentTransaction saved = saveAndFlush(tx);
                auditStatusChange(saved, from, "GATEWAY_WEBHOOK", null);
                publishPaymentCompletedEvent(saved);
            }
            case FAILED -> {
                String mismatch = amountMismatch(tx, result.getAmount(), result.getCurrency(), false);
                if (mismatch != null) {
                    log.warn("Webhook failure for {} refused: {}", tx.getTransactionCode(), mismatch);
                    return "AMOUNT_MISMATCH";
                }
                tx.markFailed(result.getFailureReason() != null ? result.getFailureReason() : "Reported failed by the provider",
                        result.getRawPayload());
                auditStatusChange(saveAndFlush(tx), from, "GATEWAY_WEBHOOK", tx.getFailureReason());
            }
            case PENDING -> {
                tx.markPending(result.getRawPayload());
                auditStatusChange(saveAndFlush(tx), from, "GATEWAY_WEBHOOK", null);
            }
            default -> {
                return "IGNORED_TRANSITION";
            }
        }
        log.info("Webhook moved transaction {} from {} to {}", tx.getTransactionCode(), from, target);
        return "APPLIED";
    }

    /**
     * Audit entry for an authenticated gateway success that was not applied. It is not a status change (the payment
     * keeps its status) and repeated deliveries of the same event add no further entry. The actor is the system.
     * Only the provider's payment (or order) id, the outcome and the time are kept; the payload is not.
     */
    private void recordIgnoredSuccess(PaymentTransaction tx, WebhookProcessingResult result, String outcome, String reason) {
        recordIgnoredEvent(tx, result, PaymentStatus.SUCCESS.name(), outcome, reason);
    }

    /**
     * Audit entry for an authenticated gateway event that was recorded but not applied ({@code event} is SUCCESS for a
     * refused success, {@value #UNSUPPORTED_EVENT} for an event that reports no payment status). The payment keeps its
     * status; repeated deliveries of the same event add no further entry. For an unsupported event the provider's event
     * name (trimmed) is kept so different events are told apart.
     */
    private void recordIgnoredEvent(PaymentTransaction tx, WebhookProcessingResult result, String event, String outcome,
                                    String reason) {
        String reference = result.getProviderTransactionId() != null ? result.getProviderTransactionId() : result.getProviderOrderId();
        String providerEvent = UNSUPPORTED_EVENT.equals(event) ? providerEventName(result.getProviderEvent()) : null;
        Map<String, Object> key = AdminAuditService.values("source", IGNORED_EVENT_SOURCE, "event", event,
                "outcome", outcome, "providerReference", reference, "providerEvent", providerEvent);
        if (auditService.hasEntry(AUDIT_ENTITY, tx.getId(), key)) {
            log.info("Ignored gateway event {} for {} was already recorded", event, tx.getTransactionCode());
            return;
        }
        auditService.record(AUDIT_ENTITY, tx.getId(), AdminAuditService.Action.UPDATE,
                AdminAuditService.values("status", tx.getStatus()),
                AdminAuditService.values("transactionCode", tx.getTransactionCode(), "source", IGNORED_EVENT_SOURCE,
                        "event", event, "outcome", outcome, "providerReference", reference, "providerEvent", providerEvent,
                        "provider", tx.getPaymentProvider(), "reason", reason, "receivedAt", Instant.now().toString()));
    }

    /** The provider's event name, limited to {@value #PROVIDER_EVENT_MAX} characters; "unknown" when it sent none. */
    private static String providerEventName(String name) {
        if (name == null || name.isBlank()) {
            return "unknown";
        }
        String clean = name.strip();
        return clean.length() > PROVIDER_EVENT_MAX ? clean.substring(0, PROVIDER_EVENT_MAX) : clean;
    }

    /**
     * Compares a provider-reported amount and currency with the stored ones (decimal comparison). Returns why they
     * do not match, or null. With {@code required}, a missing amount or currency is itself a mismatch.
     */
    static String amountMismatch(PaymentTransaction tx, BigDecimal amount, String currency, boolean required) {
        if (required && (amount == null || currency == null || currency.isBlank())) {
            return "the provider did not report the amount and currency";
        }
        if (amount != null && !PaymentRules.sameAmount(amount, tx.getAmount())) {
            return "the provider reported " + amount.toPlainString() + " but the payment is for " + tx.getAmount().toPlainString();
        }
        if (currency != null && !currency.isBlank() && !PaymentRules.sameCurrency(currency, tx.getCurrency())) {
            return "the provider reported currency " + currency + " but the payment is in " + tx.getCurrency();
        }
        return null;
    }

    // ------------------------------------------------------------------ stale payments (D8)

    @Override
    @Transactional(transactionManager = "masterTransactionManager")
    public int cancelOpenPaymentsForSubscription(UUID subscriptionId, String reason) {
        if (subscriptionId == null) {
            return 0;
        }
        locks.subscription(subscriptionId);
        return cancelOpen(paymentTransactionRepository.findBySubscriptionId(subscriptionId), reason);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager")
    public int cancelOpenPaymentsForOnboarding(UUID onboardingId, String reason) {
        if (onboardingId == null) {
            return 0;
        }
        List<PaymentTransaction> payments = paymentTransactionRepository.findByOnboardingId(onboardingId);
        // Same lock order as every other payment change: the subscriptions first (in a fixed order), then the payments.
        payments.stream().map(PaymentTransaction::getSubscriptionId).filter(Objects::nonNull).distinct().sorted()
                .forEach(locks::subscription);
        return cancelOpen(payments, reason);
    }

    /** Cancels the open (INITIATED/PENDING) payments; settled and closed ones are left exactly as they are. */
    private int cancelOpen(List<PaymentTransaction> payments, String reason) {
        int cancelled = 0;
        for (PaymentTransaction tx : payments) {
            if (!tx.isOpen()) {
                continue;
            }
            locks.payment(tx);
            if (!tx.isOpen()) {
                continue;
            }
            PaymentStatus from = tx.getStatus();
            tx.markCancelled(reason);
            auditStatusChange(saveAndFlush(tx), from, "SYSTEM_CANCELLATION", reason);
            cancelled++;
            log.info("Cancelled open payment {}: {}", tx.getTransactionCode(), reason);
        }
        return cancelled;
    }

    // ------------------------------------------------------------------ platform cancellation (Phase 2)

    @Override
    @Transactional(transactionManager = "masterTransactionManager")
    public PaymentTransactionResponse cancelPayment(UUID paymentId, PaymentStatus expectedStatus, String reason) {
        requirePageState(expectedStatus);
        String cleanReason = requiredText(reason, PaymentRules.REASON_MAX, "Give a reason for cancelling the payment.", "The reason");
        PaymentTransaction tx = paymentTransactionRepository.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("PaymentTransaction", paymentId));
        lockForChange(tx);
        requireExpected(tx, expectedStatus);
        String refusal = PaymentRules.cancellationRefusal(tx, Instant.now());
        if (refusal != null) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, refusal);
        }
        PaymentStatus from = tx.getStatus();
        tx.markCancelled(cleanReason);
        PaymentTransaction saved = saveAndFlush(tx);
        auditStatusChange(saved, from, "PLATFORM_CANCELLATION", cleanReason);
        if (eventPublisher != null) {
            // The onboarding workflow reopens payment for the application when this was its last open payment.
            eventPublisher.publishEvent(PaymentCancelledEvent.builder()
                    .transactionCode(saved.getTransactionCode())
                    .schoolId(saved.getSchoolId())
                    .subscriptionId(saved.getSubscriptionId())
                    .onboardingId(saved.getOnboardingId())
                    .reason(cleanReason)
                    .build());
        }
        log.info("Platform cancelled payment {}", saved.getTransactionCode());
        return paymentMapper.toResponse(saved);
    }

    private void publishPaymentCompletedEvent(PaymentTransaction tx) {
        if (eventPublisher != null) {
            eventPublisher.publishEvent(PaymentCompletedEvent.builder()
                    .transactionCode(tx.getTransactionCode())
                    .schoolId(tx.getSchoolId())
                    .subscriptionId(tx.getSubscriptionId())
                    .onboardingId(tx.getOnboardingId())
                    .amount(tx.getAmount())
                    .currency(tx.getCurrency())
                    .paymentProvider(tx.getPaymentProvider())
                    .paymentMethod(tx.getPaymentMethod())
                    .status(tx.getStatus())
                    .providerTransactionId(tx.getProviderTransactionId())
                    .completedAt(tx.getCompletedAt())
                    .build());
        }
    }

    // ------------------------------------------------------------------ refunds (full only)

    @Override
    @Transactional(transactionManager = "masterTransactionManager")
    public PaymentRefundResponse refundPayment(PaymentRefundRequest request) {
        log.info("Processing refund for transaction code: {}, amount: {}", request.getTransactionCode(), request.getAmount());
        PaymentTransaction tx = paymentTransactionRepository.findByTransactionCode(request.getTransactionCode())
                .orElseThrow(() -> new ResourceNotFoundException("PaymentTransaction", request.getTransactionCode()));
        return refund(tx, null, request.getAmount(), request.getReason(), null);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager")
    public PaymentRefundResponse refundPayment(UUID paymentId, PaymentStatus expectedStatus, String reason, String offlineReference) {
        requirePageState(expectedStatus);
        String cleanReason = requiredText(reason, PaymentRules.REASON_MAX, "Give a reason for the refund.", "The reason");
        String cleanReference = optionalText(offlineReference, PaymentRules.REFERENCE_MAX, "The refund reference");
        PaymentTransaction tx = paymentTransactionRepository.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("PaymentTransaction", paymentId));
        log.info("Platform refund of payment {}", tx.getTransactionCode());
        // Always the full amount: the amount is never taken from the page.
        return refund(tx, expectedStatus, tx.getAmount(), cleanReason, cleanReference);
    }

    /**
     * Full refund. The payment row is locked, and its status re-read, before the gateway is called, so of two concurrent
     * refunds only the first reaches the gateway; the second then finds the payment REFUNDED and is refused. The linked
     * subscription and application are not changed.
     *
     * <p>Residual risk (deferred, G6): the gateway call is not part of the database transaction. If a real gateway
     * refunded the money and this transaction then failed to commit, the payment would still read SUCCESS. The
     * gateways are simulated today, so no money moves.
     */
    private PaymentRefundResponse refund(PaymentTransaction tx, PaymentStatus expectedStatus, BigDecimal amount, String reason,
                                         String offlineReference) {
        locks.payment(tx);
        requireExpected(tx, expectedStatus);
        if (!tx.canTransitionTo(PaymentStatus.REFUNDED)) {
            throw new InvalidStateTransitionException("PaymentTransaction", tx.getStatus().name(), PaymentStatus.REFUNDED.name());
        }
        // Only full refunds are recorded: there is no record of partial refund amounts, so a partial refund would mark
        // the whole payment refunded.
        if (!PaymentRules.sameAmount(amount, tx.getAmount())) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "Only full refunds are supported: the refund amount must equal "
                    + "the payment amount (" + money(tx.getCurrency(), tx.getAmount()) + ").");
        }
        if (offlineReference != null && tx.getPaymentProvider() != PaymentProvider.MANUAL) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "An offline refund reference applies only to manual payments.");
        }

        // The transaction code is the refund's reference at the gateway.
        PaymentGatewayProvider gateway = gatewayRegistry.getGateway(tx.getPaymentProvider());
        PaymentRefundResult result = gateway.processRefund(GatewayRefundRequest.builder()
                .transactionCode(tx.getTransactionCode())
                .providerTransactionId(tx.getProviderTransactionId())
                .amount(tx.getAmount())
                .reason(reason)
                .build());
        if (!result.isSuccessful()) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "Refund failed: " + result.getFailureReason());
        }

        Map<String, Object> refund = new LinkedHashMap<>();
        refund.put("refundId", result.getRefundId());
        refund.put("amount", tx.getAmount().toPlainString());
        refund.put("reason", reason);
        if (offlineReference != null) {
            refund.put("offlineReference", offlineReference);
        }
        if (result.getRawResponse() != null) {
            refund.put("provider", result.getRawResponse());
        }
        PaymentStatus from = tx.getStatus();
        tx.markRefunded(refund);
        auditStatusChange(saveAndFlush(tx), from, "REFUND", reason, "refundId", result.getRefundId(),
                "offlineReference", offlineReference);

        log.info("Refund completed for transaction: {}, refundId: {}", tx.getTransactionCode(), result.getRefundId());
        return PaymentRefundResponse.builder()
                .transactionCode(tx.getTransactionCode())
                .refundId(result.getRefundId())
                .amount(tx.getAmount())
                .status("REFUNDED")
                .refundedAt(Instant.now())
                .message("Refund processed successfully")
                .build();
    }

    // ------------------------------------------------------------------ eligibility (payment page)

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public Operations operations(UUID paymentId) {
        PaymentTransaction tx = paymentTransactionRepository.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("PaymentTransaction", paymentId));
        return new Operations(confirmationRefusal(tx), PaymentRules.cancellationRefusal(tx, Instant.now()),
                tx.getStatus() == PaymentStatus.SUCCESS ? null : "Only a successful payment can be refunded.");
    }

    /** Why the payment page may not confirm this payment now, or null: the checks of {@link #confirm}, without locking. */
    private String confirmationRefusal(PaymentTransaction tx) {
        if (tx.getPaymentProvider() != PaymentProvider.MANUAL) {
            return "Only manual (offline) payments are confirmed by staff.";
        }
        if (!tx.isOpen()) {
            return "Only an open payment can be confirmed.";
        }
        try {
            requireConfirmable(tx, true);
            return null;
        } catch (BusinessException | ResourceNotFoundException refused) {
            return refused.getMessage();
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Locks the payment's subscription and then the payment (the order of {@link PaymentLocks}), re-reading both. */
    private void lockForChange(PaymentTransaction tx) {
        locks.subscription(tx.getSubscriptionId());
        locks.payment(tx);
    }

    /** Whether another payment of the same subscription is already SUCCESS (read under the subscription lock). */
    private boolean otherSuccess(PaymentTransaction tx) {
        return tx.getSubscriptionId() != null && paymentTransactionRepository
                .existsBySubscriptionIdAndStatusAndIdNot(tx.getSubscriptionId(), PaymentStatus.SUCCESS, tx.getId());
    }

    private void requireNoOtherSuccess(PaymentTransaction tx) {
        if (otherSuccess(tx)) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "The subscription of payment " + tx.getTransactionCode()
                    + " has already been paid by another payment, so this payment cannot also be recorded as paid.");
        }
    }

    /** Platform operations always carry the status the page showed. */
    private static void requirePageState(PaymentStatus expectedStatus) {
        if (expectedStatus == null) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "The page is out of date. Reload it and try again.");
        }
    }

    /** Refuses when the payment is no longer in the status the page showed (checked after locking). */
    private static void requireExpected(PaymentTransaction tx, PaymentStatus expectedStatus) {
        if (expectedStatus != null && tx.getStatus() != expectedStatus) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, "This payment changed after the page was loaded: it is now "
                    + tx.getStatus().name().toLowerCase(Locale.ROOT) + ". Nothing was changed; check its current state.");
        }
    }

    private static String requiredText(String value, int max, String missing, String what) {
        String clean = optionalText(value, max, what);
        if (clean == null) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, missing);
        }
        return clean;
    }

    private static String optionalText(String value, int max, String what) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String clean = value.strip();
        if (clean.length() > max) {
            throw new BusinessException(ApiResponseCode.BUSINESS_ERROR, what + " must not exceed " + max + " characters.");
        }
        return clean;
    }

    private void auditStatusChange(PaymentTransaction tx, PaymentStatus from, String source, String reason, Object... extra) {
        Object[] base = {
                "transactionCode", tx.getTransactionCode(),
                "status", tx.getStatus(),
                "source", source,
                "reason", reason,
                "amount", tx.getAmount() != null ? tx.getAmount().toPlainString() : null,
                "currency", tx.getCurrency(),
                "provider", tx.getPaymentProvider()};
        Object[] all = new Object[base.length + extra.length];
        System.arraycopy(base, 0, all, 0, base.length);
        System.arraycopy(extra, 0, all, base.length, extra.length);
        auditService.record(AUDIT_ENTITY, tx.getId(), AdminAuditService.Action.STATUS_CHANGE,
                AdminAuditService.values("status", from), AdminAuditService.values(all));
    }

    /**
     * Saves and flushes, so a unique-key conflict surfaces here, inside the service, rather than at commit. Only the
     * payment table's own unique keys are turned into a 409; any other integrity error is rethrown unchanged. The
     * exception still rolls the whole transaction back.
     */
    private PaymentTransaction saveAndFlush(PaymentTransaction tx) {
        try {
            PaymentTransaction saved = paymentTransactionRepository.save(tx);
            paymentTransactionRepository.flush();
            return saved != null ? saved : tx;
        } catch (DataIntegrityViolationException e) {
            String constraint = constraintName(e);
            if (UQ_IDEMPOTENCY_KEY.equals(constraint)) {
                throw new DuplicateResourceException("A payment with this idempotency key already exists. "
                        + "Retry with the same key to get it, or use a new key for a new payment.");
            }
            if (UQ_PROVIDER_TXN.equals(constraint)) {
                throw new DuplicateResourceException("This payment reference is already recorded on another payment.");
            }
            if (UQ_TRANSACTION_CODE.equals(constraint)) {
                throw new DuplicateResourceException("The payment could not be created because of a conflicting code. Retry.");
            }
            throw e;
        }
    }

    /** Name of the violated constraint, lower-cased, from Hibernate's exception; null when unknown. */
    static String constraintName(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof org.hibernate.exception.ConstraintViolationException cve && cve.getConstraintName() != null) {
                String name = cve.getConstraintName().toLowerCase(Locale.ROOT);
                int dot = name.lastIndexOf('.');
                return dot >= 0 ? name.substring(dot + 1) : name;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return null;
    }

    private static String normalizedCurrency(String currency) {
        return currency == null || currency.isBlank() ? "INR" : currency.strip().toUpperCase(Locale.ROOT);
    }

    private static String money(String currency, BigDecimal amount) {
        return normalizedCurrency(currency) + " " + (amount == null ? "0.00" : amount.setScale(2, RoundingMode.HALF_UP).toPlainString());
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public PaymentTransactionResponse getTransactionByCode(String transactionCode) {
        PaymentTransaction tx = paymentTransactionRepository.findByTransactionCode(transactionCode)
                .orElseThrow(() -> new ResourceNotFoundException("PaymentTransaction", transactionCode));
        return paymentMapper.toResponse(tx);
    }

    @Override
    @Transactional(readOnly = true, transactionManager = "masterTransactionManager")
    public PagedApiResponse<PaymentTransactionResponse> getTransactionsBySchool(UUID schoolId, Pageable pageable) {
        if (!schoolRepository.existsById(schoolId)) {
            throw new ResourceNotFoundException("School", schoolId);
        }
        Page<PaymentTransaction> page = paymentTransactionRepository.findBySchoolId(schoolId, pageable);
        return PagedApiResponse.of(ApiResponseCode.SUCCESS, "Payment transactions retrieved successfully",
                page.getContent().stream().map(paymentMapper::toResponse).toList(), page);
    }
}
