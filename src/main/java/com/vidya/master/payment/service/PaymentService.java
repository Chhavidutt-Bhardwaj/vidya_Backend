package com.vidya.master.payment.service;

import com.vidya.common.api.PagedApiResponse;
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
import com.vidya.master.payment.gateway.model.WebhookProcessingResult;
import org.springframework.data.domain.Pageable;

import java.util.Map;
import java.util.UUID;

public interface PaymentService {

    InitiatePaymentResponse initiatePayment(InitiatePaymentRequest request);

    PaymentTransactionResponse verifyPayment(VerifyPaymentRequest request);

    PaymentTransactionResponse confirmManualPayment(ManualPaymentConfirmRequest request);

    WebhookProcessingResult processWebhook(PaymentProvider provider, String payload, Map<String, String> headers);

    PaymentRefundResponse refundPayment(PaymentRefundRequest request);

    PaymentTransactionResponse getTransactionByCode(String transactionCode);

    /**
     * Cancels the open (INITIATED/PENDING) payments of a subscription, for example when an unpaid subscription is
     * replaced. Settled and closed payments are not touched. Returns how many were cancelled.
     */
    int cancelOpenPaymentsForSubscription(UUID subscriptionId, String reason);

    /** Cancels the open (INITIATED/PENDING) payments of an onboarding application, for example when it is waived. */
    int cancelOpenPaymentsForOnboarding(UUID onboardingId, String reason);

    PagedApiResponse<PaymentTransactionResponse> getTransactionsBySchool(UUID schoolId, Pageable pageable);

    // ------------------------------------------------------------------ platform operations (Step 3.9 Phase 2)
    // Called only through PlatformPaymentOperationsService, which authorizes them. Each one locks the payment (and its
    // subscription), refuses with a message when the payment's status is no longer {@code expectedStatus} (the status
    // the page showed), re-checks every rule, and changes nothing when it refuses.

    /**
     * Which platform operations the payment allows now. Each value is null when the operation is allowed, otherwise
     * the reason it is not. Uses the same rules as the operations themselves; the operations check them again.
     */
    record Operations(String confirmRefusal, String cancelRefusal, String refundRefusal) {
        public boolean canConfirm() {
            return confirmRefusal == null;
        }

        public boolean canCancel() {
            return cancelRefusal == null;
        }

        public boolean canRefund() {
            return refundRefusal == null;
        }
    }

    /** The operations the payment allows now; throws when there is no such payment. */
    Operations operations(UUID paymentId);

    /**
     * Records that the money of an open manual payment was received. Besides the rules of
     * {@link #confirmManualPayment(ManualPaymentConfirmRequest)}, a linked application must be awaiting payment
     * (PAYMENT_PENDING) and must advance to PAYMENT_COMPLETED with it, or nothing is recorded.
     */
    PaymentTransactionResponse confirmManualPayment(UUID paymentId, PaymentStatus expectedStatus, PaymentMethod method,
                                                    String reference, String notes);

    /**
     * Cancels an open payment ({@link PaymentRules#cancellationRefusal}) with a reason. When it was the last open payment
     * of an application awaiting payment, the application returns to PLAN_SELECTED so a new payment can be requested.
     */
    PaymentTransactionResponse cancelPayment(UUID paymentId, PaymentStatus expectedStatus, String reason);

    /**
     * Full refund of a successful payment. {@code offlineReference} (manual payments only) is stored internally and in
     * the audit entry and never shown. The linked subscription and application are not changed.
     */
    PaymentRefundResponse refundPayment(UUID paymentId, PaymentStatus expectedStatus, String reason, String offlineReference);
}
