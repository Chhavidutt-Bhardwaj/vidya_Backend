package com.vidya.master.subscription.dto;

import com.vidya.master.subscription.entity.SubscriptionStatus;

import java.time.LocalDate;
import java.util.UUID;

/** Query projection behind {@link SubscriptionSummary} (internal to the subscription module). */
public record SubscriptionSummaryRow(UUID schoolId, String subscriptionCode, String planCode,
                                     SubscriptionStatus status, LocalDate startDate, LocalDate endDate) {

    public SubscriptionSummary toSummary() {
        return new SubscriptionSummary(subscriptionCode, planCode, status, startDate, endDate);
    }
}
