package com.vidya.master.workflow.event;

import lombok.Builder;
import lombok.Getter;

import java.util.UUID;

/**
 * Published, inside the cancelling transaction, when platform staff cancel an open payment. The onboarding workflow
 * uses it to reopen payment for the application when its last open payment was cancelled. Not published for the
 * system cancellations that happen when a plan is re-selected or a payment is waived: those flows move the
 * application themselves.
 */
@Getter
@Builder
public class PaymentCancelledEvent {
    private final String transactionCode;
    private final UUID schoolId;
    private final UUID subscriptionId;
    private final UUID onboardingId;
    private final String reason;
}
