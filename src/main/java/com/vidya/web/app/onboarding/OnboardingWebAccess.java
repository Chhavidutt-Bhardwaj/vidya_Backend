package com.vidya.web.app.onboarding;

import com.vidya.master.onboarding.security.OnboardingAccess;

/**
 * {@code @PreAuthorize} rules of the platform Onboarding pages ({@code /app/onboarding/**}): the
 * platform-only rules of {@link OnboardingAccess}. The services check again on every call (per-application
 * rules on the workflow services, platform rules on the management service), so these are a first gate.
 */
public final class OnboardingWebAccess {

    public static final String READ = OnboardingAccess.PLATFORM_READ;
    public static final String UPDATE = OnboardingAccess.PLATFORM_UPDATE;
    public static final String VERIFY = OnboardingAccess.PLATFORM_VERIFY;
    public static final String APPROVE = OnboardingAccess.PLATFORM_APPROVE;
    public static final String WAIVE = OnboardingAccess.PLATFORM_WAIVE;
    public static final String CONFIRM_PAYMENT = OnboardingAccess.PLATFORM_CONFIRM_PAYMENT;
    public static final String PROVISION = OnboardingAccess.PLATFORM_PROVISION;
    public static final String ADMIN_CREATE = OnboardingAccess.PLATFORM_ADMIN_CREATE;
    public static final String ACTIVATE = OnboardingAccess.PLATFORM_ACTIVATE;

    private OnboardingWebAccess() {
    }
}
