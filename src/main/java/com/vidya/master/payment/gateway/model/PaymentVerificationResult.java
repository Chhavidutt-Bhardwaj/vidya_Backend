package com.vidya.master.payment.gateway.model;

import com.vidya.master.payment.entity.PaymentMethod;
import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;
import java.util.Map;

@Getter
@Builder
public class PaymentVerificationResult {
    private boolean successful;
    private String providerTransactionId;
    private String providerOrderId;
    private PaymentMethod paymentMethod;
    private String failureReason;
    private Map<String, Object> rawResponse;
    /**
     * Amount / currency the provider reports, only when they come from an authenticated source. Razorpay's
     * checkout signature covers just order and payment ids (the order, created by the platform, fixes the amount),
     * so its verification leaves these null.
     */
    private BigDecimal amount;
    private String currency;
}
