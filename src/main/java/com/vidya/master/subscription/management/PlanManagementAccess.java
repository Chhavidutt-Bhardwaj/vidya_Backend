package com.vidya.master.subscription.management;

import com.vidya.security.access.PlatformAccountRule;

/**
 * Authorization rule of Subscription Plan Management (web pages, the plan REST endpoints and the service):
 * the platform-scoped {@code SUBSCRIPTION_MANAGE} permission plus a platform account. The school-scoped
 * {@code SUBSCRIPTION_READ} permission is deliberately not accepted: plan drafts and other schools' custom prices
 * are platform information. School and community accounts never reach it, whatever permissions they were granted.
 */
public final class PlanManagementAccess {

    public static final String MANAGE = "hasAuthority('SUBSCRIPTION_MANAGE') and " + PlatformAccountRule.PLATFORM_ACCOUNT;

    private PlanManagementAccess() {
    }
}
