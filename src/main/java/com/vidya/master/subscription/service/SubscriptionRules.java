package com.vidya.master.subscription.service;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.SubscriptionPlan;
import com.vidya.master.subscription.entity.SubscriptionStatus;

import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

/**
 * Subscription eligibility and lifecycle rules. They apply when a subscription is created or changed; existing
 * subscriptions are never re-validated against them.
 */
public final class SubscriptionRules {

    /** A school may hold at most one subscription in these statuses. */
    public static final Set<SubscriptionStatus> CURRENT = EnumSet.of(SubscriptionStatus.TRIAL,
            SubscriptionStatus.ACTIVE, SubscriptionStatus.PAYMENT_PENDING, SubscriptionStatus.PAST_DUE,
            SubscriptionStatus.SUSPENDED);

    /**
     * The only statuses in which a subscription grants features (the entitlement service's TRIAL/ACTIVE query). School
     * feature overrides refine a granting subscription and never replace it.
     */
    public static final Set<SubscriptionStatus> ENTITLING = EnumSet.of(SubscriptionStatus.TRIAL, SubscriptionStatus.ACTIVE);

    /** Statuses a platform user may suspend (reactivation returns the subscription to ACTIVE). */
    public static final Set<SubscriptionStatus> SUSPENDABLE = EnumSet.of(SubscriptionStatus.ACTIVE, SubscriptionStatus.PAST_DUE);

    /**
     * Statuses a subscription may be manually renewed from (a current one is closed as EXPIRED by the renewal). A TRIAL
     * renews into a paid ACTIVE period under the same checks as an ACTIVE subscription (renewal window, plan, cycle).
     */
    public static final Set<SubscriptionStatus> RENEWABLE = EnumSet.of(SubscriptionStatus.TRIAL, SubscriptionStatus.ACTIVE,
            SubscriptionStatus.PAST_DUE, SubscriptionStatus.EXPIRED);

    /** A renewal is offered from this many days before the end date. */
    public static final int RENEWAL_WINDOW_DAYS = 30;

    private SubscriptionRules() {
    }

    /**
     * A plan a school may newly subscribe to: ACTIVE, within its effective dates, the requested cycle equal to the
     * plan's (a plan version is priced for exactly one cycle), and a custom plan only for its own school.
     */
    public static void requireSubscribable(SubscriptionPlan plan, UUID schoolId, BillingCycle requestedCycle, LocalDate today) {
        String label = label(plan);
        if (plan.getStatus() != PlanStatus.ACTIVE) {
            throw invalid(label + " is " + plan.getStatus() + "; only ACTIVE plans can be subscribed to.");
        }
        if (plan.getEffectiveFrom() != null && plan.getEffectiveFrom().isAfter(today)) {
            throw invalid(label + " is not in effect until " + plan.getEffectiveFrom() + ".");
        }
        if (plan.getEffectiveTo() != null && plan.getEffectiveTo().isBefore(today)) {
            throw invalid(label + " stopped being offered on " + plan.getEffectiveTo() + ".");
        }
        if (requestedCycle != null && requestedCycle != plan.getBillingCycle()) {
            throw invalid(label + " is priced for the " + plan.getBillingCycle() + " cycle; " + requestedCycle
                    + " was requested. Choose a plan priced for that cycle.");
        }
        requireOwnCustomPlan(plan, schoolId);
    }

    /**
     * A plan version an existing subscription may renew on: the same version, ACTIVE or DEPRECATED (grandfathered),
     * never DRAFT or ARCHIVED. Effective dates are not checked: a deprecated version has stopped being offered.
     */
    public static void requireRenewable(SubscriptionPlan plan, UUID schoolId) {
        if (plan.getStatus() != PlanStatus.ACTIVE && plan.getStatus() != PlanStatus.DEPRECATED) {
            throw invalid(label(plan) + " is " + plan.getStatus() + " and cannot be renewed.");
        }
        if (plan.getBillingCycle() == BillingCycle.ONE_TIME) {
            throw invalid(label(plan) + " is a one-time plan; it has no next period to renew.");
        }
        requireOwnCustomPlan(plan, schoolId);
    }

    private static void requireOwnCustomPlan(SubscriptionPlan plan, UUID schoolId) {
        if (plan.isCustom() && (plan.getTargetSchoolId() == null || !plan.getTargetSchoolId().equals(schoolId))) {
            throw invalid(label(plan) + " is a custom plan for another school.");
        }
    }

    /**
     * Why a subscription in {@code status} ending on {@code endDate} cannot be renewed on {@code today} because of its
     * status or dates; null when those allow it (the plan and the school's other subscriptions are checked separately).
     */
    public static String renewalRefusal(String code, SubscriptionStatus status, LocalDate endDate, LocalDate today) {
        switch (status) {
            case CANCELLED:
                return code + " is cancelled; a cancelled subscription cannot be renewed. Create a new subscription instead.";
            case SUSPENDED:
                return code + " is suspended; reactivate it before renewing it.";
            case PAYMENT_PENDING:
                return code + " is awaiting payment; it can be renewed once it is active.";
            case EXPIRED:
                return null;
            default:
                break;
        }
        if (!RENEWABLE.contains(status)) {
            return code + " is " + status + "; only trial, active, past-due or expired subscriptions can be renewed.";
        }
        if (endDate == null) {
            return code + " has no end date to renew from.";
        }
        if (endDate.isAfter(today.plusDays(RENEWAL_WINDOW_DAYS))) {
            LocalDate opens = endDate.minusDays(RENEWAL_WINDOW_DAYS);
            return status == SubscriptionStatus.TRIAL
                    ? code + " is a trial whose period ends on " + endDate + ". A trial can be renewed into a paid period from "
                    + opens + " (" + RENEWAL_WINDOW_DAYS + " days before the end date); to start paying earlier, activate it or change its plan."
                    : code + " can be renewed from " + opens + " (" + RENEWAL_WINDOW_DAYS + " days before it ends on " + endDate + ").";
        }
        return null;
    }

    /** End of a period starting on {@code start}; null for one-time plans. */
    public static LocalDate endDate(LocalDate start, BillingCycle cycle) {
        return switch (cycle) {
            case MONTHLY -> start.plusMonths(1);
            case QUARTERLY -> start.plusMonths(3);
            case ANNUAL -> start.plusYears(1);
            case ONE_TIME -> null;
        };
    }

    /** Guards a status change; {@code allowed} are the statuses the change may start from. */
    public static void requireTransition(SubscriptionStatus from, Set<SubscriptionStatus> allowed, SubscriptionStatus to) {
        if (!allowed.contains(from)) {
            throw new InvalidStateTransitionException("SchoolSubscription", from.name(), to.name());
        }
    }

    public static String label(SubscriptionPlan plan) {
        return plan.getPlanCode() + " v" + plan.getVersion();
    }

    private static BusinessException invalid(String message) {
        return new BusinessException("SUBSCRIPTION_ELIGIBILITY", message);
    }
}
