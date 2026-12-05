package com.vidya.master.payment.management;

import com.vidya.master.payment.dto.PaymentRefundResponse;
import com.vidya.master.payment.dto.PaymentTransactionResponse;
import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.payment.security.PaymentAccess;
import org.springframework.security.access.prepost.PreAuthorize;

import java.util.UUID;

/**
 * The three operations of the platform payment page ({@code /app/payments/{id}}). Each one is authorized here, in addition
 * to the same rule on the web handler; the rules, locking and auditing are in
 * {@link com.vidya.master.payment.service.PaymentService}, which this service only calls. {@code expectedStatus} is the
 * status the page showed: the operation is refused, with nothing changed, when the payment has moved on since.
 */
public interface PlatformPaymentOperationsService {

    /** Records that the money of an open manual payment was received ({@code PAYMENT_MANUAL_CONFIRM}, platform account). */
    @PreAuthorize(PaymentAccess.MANUAL_CONFIRM)
    PaymentTransactionResponse confirmReceived(UUID paymentId, PaymentStatus expectedStatus, PaymentMethod method,
                                               String reference, String notes);

    /** Cancels an open payment ({@code PAYMENT_MANUAL_CONFIRM}, platform account). */
    @PreAuthorize(PaymentAccess.CANCEL)
    PaymentTransactionResponse cancel(UUID paymentId, PaymentStatus expectedStatus, String reason);

    /** Refunds a successful payment in full ({@code PAYMENT_REFUND}, platform account). */
    @PreAuthorize(PaymentAccess.PLATFORM_REFUND)
    PaymentRefundResponse refundInFull(UUID paymentId, PaymentStatus expectedStatus, String reason, String offlineReference);
}
