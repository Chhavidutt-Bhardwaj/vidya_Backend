package com.vidya.master.onboarding.management;

import com.vidya.master.onboarding.entity.OnboardingStatus;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Groups the workflow statuses into the stages shown on the overview cards and used by the stage filter.
 *
 * <p>Every {@link OnboardingStatus} belongs to <b>exactly one</b> stage (checked when the class loads),
 * so the stage cards always add up to the total and no status can silently drop out of the overview.
 */
public enum OnboardingStage {

    DRAFT("Draft", "Started, not yet submitted", "clipboard", "neutral",
            EnumSet.of(OnboardingStatus.DRAFT)),
    AWAITING_REVIEW("Awaiting review", "Submitted, needs verification", "search", "primary",
            EnumSet.of(OnboardingStatus.SUBMITTED)),
    INFO_REQUESTED("Information requested", "Waiting for documents or details", "file-text", "warning",
            EnumSet.of(OnboardingStatus.VERIFICATION_PENDING)),
    AWAITING_PLAN("Awaiting plan", "Verified, no plan selected", "package", "primary",
            EnumSet.of(OnboardingStatus.VERIFIED)),
    AWAITING_PAYMENT("Awaiting payment", "Plan selected, payment open", "wallet", "warning",
            EnumSet.of(OnboardingStatus.PLAN_SELECTED, OnboardingStatus.PAYMENT_PENDING)),
    AWAITING_APPROVAL("Awaiting approval", "Payment settled or waived", "shield", "primary",
            EnumSet.of(OnboardingStatus.PAYMENT_COMPLETED, OnboardingStatus.PAYMENT_WAIVED, OnboardingStatus.APPROVAL_PENDING)),
    READY_TO_PROVISION("Ready for provisioning", "Approved", "server", "primary",
            EnumSet.of(OnboardingStatus.APPROVED)),
    PROVISIONING("Provisioning", "Tenant being set up or awaiting activation", "flow", "primary",
            EnumSet.of(OnboardingStatus.PROVISIONING, OnboardingStatus.PROVISIONED)),
    NEEDS_ATTENTION("Needs attention", "Provisioning failed", "alert", "danger",
            EnumSet.of(OnboardingStatus.PROVISIONING_FAILED, OnboardingStatus.FAILED)),
    ACTIVE("Activated", "School is live", "check", "success",
            EnumSet.of(OnboardingStatus.ACTIVE)),
    REJECTED("Rejected", "Application declined", "x", "danger",
            EnumSet.of(OnboardingStatus.REJECTED)),
    CANCELLED("Cancelled", "Application withdrawn", "minus", "neutral",
            EnumSet.of(OnboardingStatus.CANCELLED));

    private final String label;
    private final String hint;
    private final String icon;
    private final String tone;
    private final Set<OnboardingStatus> statuses;

    OnboardingStage(String label, String hint, String icon, String tone, Set<OnboardingStatus> statuses) {
        this.label = label;
        this.hint = hint;
        this.icon = icon;
        this.tone = tone;
        this.statuses = Set.copyOf(statuses);
    }

    private static final Map<OnboardingStatus, OnboardingStage> BY_STATUS = new EnumMap<>(OnboardingStatus.class);

    static {
        for (OnboardingStage stage : values()) {
            for (OnboardingStatus status : stage.statuses) {
                if (BY_STATUS.put(status, stage) != null) {
                    throw new IllegalStateException("Onboarding status " + status + " is in more than one stage");
                }
            }
        }
        if (BY_STATUS.size() != OnboardingStatus.values().length) {
            Set<OnboardingStatus> missing = EnumSet.allOf(OnboardingStatus.class);
            missing.removeAll(BY_STATUS.keySet());
            throw new IllegalStateException("Onboarding statuses without a stage: " + missing);
        }
    }

    public static OnboardingStage of(OnboardingStatus status) {
        return status == null ? null : BY_STATUS.get(status);
    }

    public String label() {
        return label;
    }

    public String hint() {
        return hint;
    }

    public String icon() {
        return icon;
    }

    public String tone() {
        return tone;
    }

    public Set<OnboardingStatus> statuses() {
        return statuses;
    }
}
