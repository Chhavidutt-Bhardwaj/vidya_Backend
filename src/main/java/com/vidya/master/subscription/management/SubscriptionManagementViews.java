package com.vidya.master.subscription.management;

import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.PlanTier;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.master.subscription.service.SubscriptionPricing;
import com.vidya.security.accessmanagement.AccessManagementViews.AuditEntry;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Read models and commands of the platform school-subscription pages. */
public final class SubscriptionManagementViews {

    public static final int HISTORY = 30;
    public static final int MAX_REASON = 500;
    public static final int MAX_NOTES = 1000;

    private SubscriptionManagementViews() {
    }

    /** Date-based reports (report-only: nothing is expired, ended or suspended because of them). */
    public enum Report {
        /** A current subscription whose end date has passed. */
        PAST_END,
        /** A TRIAL subscription whose trial end date has passed. */
        TRIAL_ENDED,
        /** A current subscription ending within the next 30 days. */
        ENDING_SOON
    }

    /** Directory filters; nulls mean "any". */
    public record Criteria(String q, SubscriptionStatus status, String planCode, BillingCycle cycle, Report report) {
    }

    public record Overview(Map<SubscriptionStatus, Long> counts, long pastEnd, long trialEnded, long endingSoon,
                           long schoolsWithDuplicates) {

        public long count(SubscriptionStatus status) {
            return counts.getOrDefault(status, 0L);
        }

        public long total() {
            return counts.values().stream().mapToLong(Long::longValue).sum();
        }
    }

    public record SchoolRef(UUID id, String code, String name, String status) {
    }

    public record Row(UUID id, String code, UUID schoolId, String schoolCode, String schoolName, UUID planId,
                      String planCode, Integer planVersion, SubscriptionStatus status, BillingCycle cycle,
                      BigDecimal finalAmount, String currency, LocalDate startDate, LocalDate endDate,
                      LocalDate trialEndDate, boolean autoRenew, boolean pastEnd, boolean trialEnded, boolean endingSoon) {
    }

    /** A school holding more than one current subscription (reported; nothing is changed automatically). */
    public record Duplicate(SchoolRef school, List<Row> subscriptions) {
    }

    /** Where a feature's state for the school comes from. */
    public enum Source { PLAN, OVERRIDE, NONE, INACTIVE }

    public record EntitlementLine(String featureCode, String name, boolean featureActive, boolean inPlan,
                                  Integer planLimit, boolean enabled, Integer limit, Source source) {
    }

    public record EntitlementGroup(String module, List<EntitlementLine> items) {
    }

    public record OverrideLine(String featureCode, String featureName, boolean featureActive, boolean enabled,
                               Integer limit, BigDecimal addonPrice, String notes, String byName, Instant updatedAt) {
    }

    public record PaymentLine(String transactionCode, BigDecimal amount, String currency, PaymentStatus status,
                              String provider, String method, Instant createdAt, Instant completedAt) {
    }

    public record FeatureOption(String code, String name, String module, boolean active) {
    }

    /** A plan version a school may newly subscribe to. */
    public record PlanOption(UUID id, String code, int version, String name, PlanTier tier, BillingCycle cycle,
                             BigDecimal price, String currency, int trialDays, boolean custom) {

        public String label() {
            return code + " v" + version;
        }
    }

    public record SubscriptionDetail(
            UUID id, String code, long version, SchoolRef school,
            UUID planId, String planCode, Integer planVersion, String planName, PlanStatus planStatus, boolean planCustom,
            SubscriptionStatus status, BillingCycle cycle, BigDecimal baseAmount, BigDecimal discountAmount,
            String discountReason, BigDecimal taxAmount, BigDecimal finalAmount, String currency,
            LocalDate startDate, LocalDate endDate, LocalDate trialEndDate, boolean autoRenew,
            Instant createdAt, String createdByName, Instant updatedAt,
            boolean pastEnd, boolean trialEnded, boolean endingSoon,
            List<EntitlementGroup> entitlements, List<OverrideLine> overrides, List<FeatureOption> featureOptions,
            List<PaymentLine> payments, List<AuditEntry> history, List<Row> schoolSubscriptions, int schoolCurrentCount,
            String renewRestriction, LocalDate renewalStart, SubscriptionPricing.Quote renewalQuote) {

        public boolean current() {
            return com.vidya.master.subscription.service.SubscriptionRules.CURRENT.contains(status);
        }

        public boolean canCancel() {
            return current();
        }

        public boolean canSuspend() {
            return com.vidya.master.subscription.service.SubscriptionRules.SUSPENDABLE.contains(status);
        }

        public boolean canReactivate() {
            return status == SubscriptionStatus.SUSPENDED;
        }

        public boolean canRenew() {
            return renewRestriction == null;
        }

        public boolean canChangePlan() {
            return current() && schoolCurrentCount <= 1;
        }

        public boolean duplicates() {
            return schoolCurrentCount > 1;
        }
    }

    /** The school part of the "new subscription" and "change plan" pages. */
    public record SubscribeContext(SchoolRef school, List<PlanOption> plans, List<Row> current) {

        /** Why a new subscription cannot be added now (the "new subscription" page only); null when it can. */
        public String blockedReason() {
            if (current.size() > 1) {
                return school.code() + " has " + current.size() + " current subscriptions. Resolve them first.";
            }
            if (current.size() == 1) {
                return school.code() + " already has the current subscription " + current.get(0).code()
                        + ". Cancel it, renew it or change its plan instead.";
            }
            return null;
        }
    }

    /** A priced selection (server-side quote) shown before confirming. */
    public record Preview(PlanOption plan, SubscriptionPricing.Quote quote, boolean trial, LocalDate trialEnd,
                          LocalDate start, LocalDate end) {
    }

    /** The requested terms of a new subscription (validated by the service, never trusted). */
    public record SubscribeCommand(UUID planId, boolean trial, boolean autoRenew, BigDecimal discount, String discountReason) {
    }
}
