package com.vidya.master.subscription.dto;

import com.vidya.master.subscription.entity.SubscriptionStatus;

import java.time.LocalDate;
import java.util.Comparator;

/**
 * A school's current subscription in brief, for lists and overviews.
 *
 * <p>"Current" = the subscription that best describes the school today: a live one (ACTIVE, then
 * TRIAL) before one that needs payment, before one that has ended; the most recent start date wins a tie.
 */
public record SubscriptionSummary(String subscriptionCode, String planCode, SubscriptionStatus status,
                                  LocalDate startDate, LocalDate endDate) {

    /** Orders summaries so the current subscription comes first. */
    public static final Comparator<SubscriptionSummary> CURRENT_FIRST = Comparator
            .comparingInt((SubscriptionSummary s) -> rank(s.status()))
            .thenComparing(SubscriptionSummary::startDate, Comparator.nullsLast(Comparator.reverseOrder()));

    static int rank(SubscriptionStatus status) {
        if (status == null) {
            return 99;
        }
        return switch (status) {
            case ACTIVE -> 0;
            case TRIAL -> 1;
            case PAST_DUE -> 2;
            case PAYMENT_PENDING -> 3;
            case SUSPENDED -> 4;
            case EXPIRED -> 5;
            case CANCELLED -> 6;
        };
    }
}
