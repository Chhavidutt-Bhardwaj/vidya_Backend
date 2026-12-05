package com.vidya.master.subscription.dto;

import com.vidya.master.subscription.entity.BillingCycle;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Request payload for subscribing a school to a plan.
 */
public record SubscribeSchoolRequest(
        @NotNull(message = "School ID is required")
        UUID schoolId,

        @NotNull(message = "Plan ID is required")
        UUID planId,

        BillingCycle billingCycle,

        @DecimalMin(value = "0.00", message = "Discount amount must not be negative")
        BigDecimal discountAmount,

        boolean autoRenew,

        boolean isTrial,

        /** Why a discount is given; required when {@code discountAmount} is above zero. */
        @jakarta.validation.constraints.Size(max = 500, message = "Discount reason can have at most 500 characters")
        String discountReason
) {

    /** A request without a discount reason (no discount, or callers that predate the reason). */
    public SubscribeSchoolRequest(UUID schoolId, UUID planId, BillingCycle billingCycle, BigDecimal discountAmount,
                                  boolean autoRenew, boolean isTrial) {
        this(schoolId, planId, billingCycle, discountAmount, autoRenew, isTrial, null);
    }
}
