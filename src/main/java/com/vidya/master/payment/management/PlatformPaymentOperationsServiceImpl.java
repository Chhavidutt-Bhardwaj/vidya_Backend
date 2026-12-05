package com.vidya.master.payment.management;

import com.vidya.master.payment.dto.PaymentRefundResponse;
import com.vidya.master.payment.dto.PaymentTransactionResponse;
import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.payment.service.PaymentService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Authorized entry to the payment service for the payment page. Holds no rules of its own: each method runs in the
 * payment service's transaction, which locks, re-checks, changes and audits.
 */
@Service
@RequiredArgsConstructor
public class PlatformPaymentOperationsServiceImpl implements PlatformPaymentOperationsService {

    private final PaymentService paymentService;

    @Override
    public PaymentTransactionResponse confirmReceived(UUID paymentId, PaymentStatus expectedStatus, PaymentMethod method,
                                                      String reference, String notes) {
        return paymentService.confirmManualPayment(paymentId, expectedStatus, method, reference, notes);
    }

    @Override
    public PaymentTransactionResponse cancel(UUID paymentId, PaymentStatus expectedStatus, String reason) {
        return paymentService.cancelPayment(paymentId, expectedStatus, reason);
    }

    @Override
    public PaymentRefundResponse refundInFull(UUID paymentId, PaymentStatus expectedStatus, String reason, String offlineReference) {
        return paymentService.refundPayment(paymentId, expectedStatus, reason, offlineReference);
    }
}
