package com.vidya.master.onboarding.management;

import com.vidya.master.onboarding.entity.OnboardingStatus;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The workflow actions the platform Onboarding pages offer, with the statuses each is offered in and the
 * database permissions it needs.
 *
 * <p>This decides which buttons are shown and lets the web handlers refuse an action early with a clear
 * message. It is <b>not</b> the authority: every action is checked again by the service that performs it
 * ({@code @PreAuthorize} rules and the transition table in {@link OnboardingStatus}), inside the
 * transaction that changes the record.
 */
public enum OnboardingAction {

    VERIFY("Verify application", List.of("ONBOARDING_VERIFY"),
            f -> f.status() == OnboardingStatus.SUBMITTED || f.status() == OnboardingStatus.VERIFICATION_PENDING),
    REQUEST_INFO("Request more information", List.of("ONBOARDING_VERIFY"),
            f -> f.status() == OnboardingStatus.SUBMITTED),
    REJECT("Reject application", List.of("ONBOARDING_APPROVE"),
            f -> f.status() != OnboardingStatus.REJECTED && f.status().canTransitionTo(OnboardingStatus.REJECTED)),
    /** Not while a payment is open: a new plan would leave that payment request behind. */
    SELECT_PLAN("Select plan", List.of("ONBOARDING_UPDATE"),
            f -> f.status() == OnboardingStatus.VERIFIED || f.status() == OnboardingStatus.PLAN_SELECTED),
    REQUEST_MANUAL_PAYMENT("Request offline payment", List.of("ONBOARDING_UPDATE"),
            f -> f.status() == OnboardingStatus.PLAN_SELECTED && f.payableSubscription()),
    CONFIRM_MANUAL_PAYMENT("Confirm payment received", List.of("PAYMENT_MANUAL_CONFIRM", "ONBOARDING_UPDATE"),
            f -> f.status() == OnboardingStatus.PAYMENT_PENDING && f.hasOpenManualPayment()),
    WAIVE_PAYMENT("Waive payment", List.of("ONBOARDING_PAYMENT_WAIVE"),
            f -> f.status() == OnboardingStatus.PLAN_SELECTED || f.status() == OnboardingStatus.PAYMENT_PENDING),
    APPROVE("Approve application", List.of("ONBOARDING_APPROVE"),
            f -> f.status() == OnboardingStatus.PAYMENT_COMPLETED || f.status() == OnboardingStatus.PAYMENT_WAIVED
                    || f.status() == OnboardingStatus.APPROVAL_PENDING),
    PROVISION("Start provisioning", List.of("TENANT_PROVISION"),
            f -> f.status() == OnboardingStatus.APPROVED),
    /** After a failure, or to resume an attempt that stopped (no change for {@code STALE_AFTER}). */
    RETRY_PROVISIONING("Retry provisioning", List.of("TENANT_PROVISION"),
            f -> f.status() == OnboardingStatus.PROVISIONING_FAILED || f.status() == OnboardingStatus.FAILED
                    || (f.status() == OnboardingStatus.PROVISIONING && !f.provisioningRunning())),
    CREATE_ADMIN("Create school administrator", List.of("ONBOARDING_ADMIN_CREATE"),
            f -> f.status() == OnboardingStatus.PROVISIONED && !f.hasSchoolAdmin()),
    /** Only once an administrator exists, so activation never creates an account whose password nobody sees. */
    ACTIVATE("Activate school", List.of("ONBOARDING_ACTIVATE", "TENANT_PROVISION"),
            f -> f.status() == OnboardingStatus.PROVISIONED && f.hasSchoolAdmin());

    /**
     * Facts about one application that decide which actions apply. {@code payableSubscription}: the latest
     * subscription has an amount above zero (a free plan has nothing to collect; it is waived instead).
     */
    public record Facts(OnboardingStatus status, boolean payableSubscription, boolean hasOpenManualPayment,
                        boolean provisioningRunning, boolean hasSchoolAdmin) {
    }

    private final String label;
    private final List<String> permissions;
    private final Predicate<Facts> applies;

    OnboardingAction(String label, List<String> permissions, Predicate<Facts> applies) {
        this.label = label;
        this.permissions = List.copyOf(permissions);
        this.applies = applies;
    }

    public String label() {
        return label;
    }

    /** Every one of these database permissions is required. */
    public List<String> permissions() {
        return permissions;
    }

    public boolean appliesTo(Facts facts) {
        return facts != null && facts.status() != null && applies.test(facts);
    }

    /** The actions that apply to the application, regardless of who is asking. */
    public static Set<OnboardingAction> applicable(Facts facts) {
        Set<OnboardingAction> result = EnumSet.noneOf(OnboardingAction.class);
        for (OnboardingAction action : values()) {
            if (action.appliesTo(facts)) {
                result.add(action);
            }
        }
        return result;
    }
}
