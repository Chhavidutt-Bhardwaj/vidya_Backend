package com.vidya.master.payment.dto;

import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.master.payment.entity.PaymentProvider;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InitiatePaymentRequest {

    @NotNull(message = "School ID is required")
    private UUID schoolId;

    /** Required: the payment is for this subscription, which must be the school's current one. */
    private UUID subscriptionId;

    private UUID onboardingId;

    /**
     * Optional and never trusted: the amount is taken from the subscription. When sent, it must equal the
     * subscription's amount, otherwise the request is refused.
     */
    @DecimalMin(value = "0.01", message = "Amount must be greater than zero")
    private BigDecimal amount;

    /** Optional and never trusted: when sent, it must equal the subscription's currency. */
    private String currency;

    @NotNull(message = "Payment provider is required")
    private PaymentProvider paymentProvider;

    private PaymentMethod paymentMethod;

    @NotBlank(message = "Idempotency key is required")
    private String idempotencyKey;

    private String customerName;

    private String customerEmail;

    private String customerPhone;

    private Map<String, String> notes;
}
