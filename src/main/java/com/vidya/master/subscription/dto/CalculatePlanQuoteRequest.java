package com.vidya.master.subscription.dto;

import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.PlanTier;

import java.math.BigDecimal;
import java.util.List;

/**
 * Request payload for calculating dynamic module-wise pricing quotes.
 */
public record CalculatePlanQuoteRequest(
        /** Informational only; the price comes from {@code planId}. */
        PlanTier tier,
        /** Optional; when given it must equal the plan's billing cycle. */
        BillingCycle billingCycle,
        /** Must be empty or absent: subscriptions cannot record purchased add-ons yet, so add-ons are not quoted. */
        List<String> selectedFeatureCodes,
        /** Accepted for compatibility; not priced (there is no capacity pricing). */
        Integer studentCount,
        /** Accepted for compatibility; not priced. */
        Integer staffCount,
        /** Must be zero or absent; use {@code discountAmount}. */
        BigDecimal discountPercentage,
        /** The plan version to price (required). */
        java.util.UUID planId,
        /** Absolute discount, at most the pre-tax subtotal. */
        @jakarta.validation.constraints.DecimalMin(value = "0.00", message = "Discount amount must not be negative")
        BigDecimal discountAmount,
        /** Required when {@code discountAmount} is above zero. */
        @jakarta.validation.constraints.Size(max = 500, message = "Discount reason can have at most 500 characters")
        String discountReason
) {
    public CalculatePlanQuoteRequest {
        if (tier == null) {
            tier = PlanTier.CUSTOM;
        }
        if (discountPercentage == null) {
            discountPercentage = BigDecimal.ZERO;
        }
    }
}
