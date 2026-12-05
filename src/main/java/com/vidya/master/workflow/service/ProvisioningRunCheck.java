package com.vidya.master.workflow.service;

import com.vidya.master.provisioning.entity.TenantProvisioning;

import java.time.Duration;
import java.time.Instant;

/**
 * Decides whether a provisioning attempt for an application in PROVISIONING may still be running.
 *
 * <p>Provisioning runs synchronously in the request that started it. An application left in PROVISIONING
 * by a crash must be resumable, but a second request must never start while the first is still creating
 * and migrating the tenant database. An attempt counts as running while the engine record is neither
 * completed nor failed and the application or the engine record changed within {@link #STALE_AFTER}.
 */
public final class ProvisioningRunCheck {

    public static final Duration STALE_AFTER = Duration.ofMinutes(15);

    private ProvisioningRunCheck() {
    }

    public static boolean running(Instant applicationUpdatedAt, TenantProvisioning record, Instant now) {
        if (record != null && (record.isCompleted() || record.isFailed())) {
            return false;
        }
        Instant lastChange = applicationUpdatedAt;
        if (record != null && record.getUpdatedAt() != null
                && (lastChange == null || record.getUpdatedAt().isAfter(lastChange))) {
            lastChange = record.getUpdatedAt();
        }
        return lastChange != null && lastChange.isAfter(now.minus(STALE_AFTER));
    }
}
