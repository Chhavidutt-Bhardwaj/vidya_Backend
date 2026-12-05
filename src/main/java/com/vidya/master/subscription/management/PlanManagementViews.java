package com.vidya.master.subscription.management;

import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.FeatureCategory;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.PlanTier;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.security.accessmanagement.AccessManagementViews.AuditEntry;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Read models and commands of Subscription Plan Management. */
public final class PlanManagementViews {

    /** The currency the platform bills in: every seeded plan, the plan default and the payment flow use INR. */
    public static final Set<String> SUPPORTED_CURRENCIES = Set.of("INR");
    public static final String DEFAULT_CURRENCY = "INR";

    /** Subscription statuses in which a school uses its plan (the entitlement service reads these). */
    public static final Set<SubscriptionStatus> IN_USE = Set.of(SubscriptionStatus.TRIAL, SubscriptionStatus.ACTIVE);

    public static final int MAX_COMPARE = 4;
    public static final int MAX_NAME = 200;
    public static final int MAX_DESCRIPTION = 2000;
    public static final int MAX_CODE = 50;

    private PlanManagementViews() {
    }

    // ------------------------------------------------------------------ directory

    public record Criteria(String q, PlanStatus status, BillingCycle cycle, PlanTier tier, Boolean custom) {
    }

    public record Overview(Map<PlanStatus, Long> counts) {
        public long count(PlanStatus status) {
            return counts.getOrDefault(status, 0L);
        }

        public long total() {
            return counts.values().stream().mapToLong(Long::longValue).sum();
        }
    }

    public record PlanRow(UUID id, String code, int version, String name, PlanStatus status, BillingCycle cycle,
                          BigDecimal price, String currency, int trialDays, PlanTier tier, boolean custom,
                          String targetSchoolName, long includedFeatures, long subscriptionsInUse, long subscriptions,
                          LocalDate effectiveFrom, LocalDate effectiveTo, Instant updatedAt) {
    }

    // ------------------------------------------------------------------ plan page

    public record SchoolRef(UUID id, String code, String name) {
    }

    /** One catalogue feature as it appears in a plan version. */
    public record Entitlement(UUID featureId, String code, String name, String description, FeatureCategory category,
                              boolean included, Integer usageLimit, boolean featureActive) {
    }

    public record ModuleGroup(String module, List<Entitlement> items) {
    }

    public record VersionRow(UUID id, int version, String name, PlanStatus status, BillingCycle cycle, BigDecimal price,
                             String currency, LocalDate effectiveFrom, LocalDate effectiveTo, long subscriptions) {
    }

    public record SubscriptionRow(String code, String schoolCode, String schoolName, SubscriptionStatus status,
                                  LocalDate startDate, LocalDate endDate, BigDecimal finalAmount, String currency) {
    }

    /**
     * A plan version with its entitlements, the subscriptions that use it, the other versions of its code and its
     * change history. {@code editRestriction} is null when the version may be edited in place (a draft nobody
     * subscribes to); otherwise it says why the terms are kept as they are.
     */
    public record PlanDetail(UUID id, String code, int version, String name, String description, PlanStatus status,
                             BillingCycle cycle, BigDecimal price, String currency, int trialDays, PlanTier tier,
                             boolean custom, SchoolRef targetSchool, LocalDate effectiveFrom, LocalDate effectiveTo,
                             long versionLock, Instant createdAt, String createdByName, Instant updatedAt,
                             String updatedByName, List<ModuleGroup> modules, int includedCount,
                             Map<SubscriptionStatus, Long> usage, long subscriptionCount, List<SubscriptionRow> subscriptions,
                             List<VersionRow> versions, List<VersionRow> olderActive, VersionRow openDraft,
                             String editRestriction, List<AuditEntry> history) {

        public boolean editable() {
            return editRestriction == null;
        }

        public boolean canPublish() {
            return status == PlanStatus.DRAFT;
        }

        public boolean canDeprecate() {
            return status == PlanStatus.ACTIVE;
        }

        /** A new version is offered once the terms are fixed: the version is published, retired or subscribed to. */
        public boolean canCreateVersion() {
            return status != PlanStatus.DRAFT || subscriptionCount > 0;
        }

        public long inUse() {
            return IN_USE.stream().mapToLong(s -> usage.getOrDefault(s, 0L)).sum();
        }

        /** Included features that are inactive in the catalogue (kept from a copied version; they cannot be added). */
        public Set<UUID> inactiveFeatureIds() {
            return modules.stream().flatMap(m -> m.items().stream()).filter(e -> !e.featureActive())
                    .map(Entitlement::featureId).collect(java.util.stream.Collectors.toUnmodifiableSet());
        }
    }

    // ------------------------------------------------------------------ catalogue and forms

    public record FeatureOption(UUID id, String code, String name, String description, FeatureCategory category,
                                boolean active) {
    }

    public record CatalogGroup(String module, List<FeatureOption> features) {
    }

    /** An included feature with its optional usage limit (null = unlimited). */
    public record EntitlementCommand(UUID featureId, Integer usageLimit) {
    }

    /** The commercial terms and entitlements of a plan version, as submitted (validated by the service). */
    public record PlanTerms(String name, String description, BillingCycle cycle, BigDecimal price, String currency,
                            Integer trialDays, PlanTier tier, LocalDate effectiveFrom, List<EntitlementCommand> entitlements) {
    }

    public record CustomPlanContext(SchoolRef school, List<VersionRow> activeCustomPlans) {
    }

    // ------------------------------------------------------------------ comparison

    public record CompareCell(boolean present, boolean included, Integer usageLimit) {
    }

    public record CompareRow(String module, String featureCode, String featureName, boolean featureActive,
                             List<CompareCell> cells) {
        public boolean differs() {
            return cells.stream().map(c -> c.included() + "/" + c.usageLimit()).distinct().count() > 1;
        }
    }

    public record Comparison(List<PlanRow> plans, List<CompareRow> rows) {
    }
}
