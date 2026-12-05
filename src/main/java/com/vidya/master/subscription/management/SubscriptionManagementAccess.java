package com.vidya.master.subscription.management;

import com.vidya.security.access.PlatformAccountRule;

/**
 * Authorization of platform school-subscription management (Step 3.8).
 *
 * <ul>
 *   <li>{@link #READ}: the platform subscription pages. {@code SUBSCRIPTION_READ} on a platform account; a school or
 *       community account holding it still sees only its own school through the existing school-scoped REST reads.</li>
 *   <li>{@link #MANAGE}: every change (create, cancel, suspend, reactivate, renew, change plan, feature overrides).
 *       {@code SUBSCRIPTION_MANAGE} on a platform account; an override granting it to a school or community account
 *       does not let that account manage subscriptions.</li>
 * </ul>
 */
public final class SubscriptionManagementAccess {

    public static final String READ = "hasAuthority('SUBSCRIPTION_READ') and " + PlatformAccountRule.PLATFORM_ACCOUNT;
    public static final String MANAGE = "hasAuthority('SUBSCRIPTION_MANAGE') and " + PlatformAccountRule.PLATFORM_ACCOUNT;

    private SubscriptionManagementAccess() {
    }
}
