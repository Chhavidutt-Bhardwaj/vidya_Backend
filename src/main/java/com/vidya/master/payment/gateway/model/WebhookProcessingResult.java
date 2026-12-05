package com.vidya.master.payment.gateway.model;

import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.master.payment.entity.PaymentStatus;
import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;
import java.util.Map;

@Getter
@Builder(toBuilder = true)
public class WebhookProcessingResult {
    private boolean handled;
    private String transactionCode;
    private String providerOrderId;
    private String providerTransactionId;
    private PaymentStatus status;
    private PaymentMethod paymentMethod;
    private String failureReason;
    private Map<String, Object> rawPayload;
    /** Amount the provider reports for the payment, in major units (e.g. rupees); null when not reported. */
    private BigDecimal amount;
    /** Currency the provider reports for the payment; null when not reported. */
    private String currency;
    /**
     * The provider's own name for the event (e.g. {@code payment.captured}), kept so an event the platform does not
     * support can be recorded as ignored. Null when the provider sent none.
     */
    private String providerEvent;
    /**
     * What the platform did with an authenticated event: APPLIED, DUPLICATE, IGNORED_TRANSITION,
     * AMOUNT_MISMATCH, PROVIDER_MISMATCH, UNSUPPORTED_EVENT (an event that maps to no payment status; {@link #status}
     * is null and nothing changes), SUBSCRIPTION_ALREADY_PAID or NOT_FOUND. Null for rejected events.
     */
    private String outcome;
}
