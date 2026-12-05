package com.vidya.master.school.service;

import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.tenant.entity.TenantStatus;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Which manual school status changes a platform administrator may make, and what each one does to the
 * school's tenant (its database and the access of every school user).
 *
 * <pre>
 *   ACTIVE    -> SUSPENDED    tenant ACTIVE/PROVISIONED -> SUSPENDED   (school users blocked)
 *   SUSPENDED -> ACTIVE       tenant SUSPENDED -> ACTIVE                 (access restored)
 *   ACTIVE    -> DEACTIVATED  tenant -> DEACTIVATED                      (school users blocked)
 *   SUSPENDED -> DEACTIVATED  tenant -> DEACTIVATED
 *   DEACTIVATED -> ARCHIVED   tenant -> ARCHIVED
 * </pre>
 *
 * DRAFT, PENDING and VERIFIED belong to the onboarding workflow, which is the only way a school becomes
 * ACTIVE the first time; they cannot be set or left here. Every other change is refused.
 */
public final class SchoolStatusPolicy {

    private static final Map<SchoolStatus, Set<SchoolStatus>> ALLOWED = new EnumMap<>(SchoolStatus.class);

    static {
        ALLOWED.put(SchoolStatus.ACTIVE, EnumSet.of(SchoolStatus.SUSPENDED, SchoolStatus.DEACTIVATED));
        ALLOWED.put(SchoolStatus.SUSPENDED, EnumSet.of(SchoolStatus.ACTIVE, SchoolStatus.DEACTIVATED));
        ALLOWED.put(SchoolStatus.DEACTIVATED, EnumSet.of(SchoolStatus.ARCHIVED));
    }

    private SchoolStatusPolicy() {
    }

    /** The statuses {@code current} may change to (empty when none). */
    public static Set<SchoolStatus> allowedTargets(SchoolStatus current) {
        Set<SchoolStatus> targets = current == null ? null : ALLOWED.get(current);
        return targets == null ? EnumSet.noneOf(SchoolStatus.class) : EnumSet.copyOf(targets);
    }

    public static boolean isAllowed(SchoolStatus from, SchoolStatus to) {
        return to != null && allowedTargets(from).contains(to);
    }

    /**
     * The tenant status that goes with the school's new status, given the tenant's current status, or
     * empty when the tenant must be left as it is.
     *
     * <p>Reactivation only lifts a suspension: a tenant that is not SUSPENDED (for example still
     * provisioning, or deactivated) is never made ACTIVE by this path.
     */
    public static Optional<TenantStatus> tenantStatusFor(SchoolStatus newSchoolStatus, TenantStatus tenantStatus) {
        if (tenantStatus == null) {
            return Optional.empty();
        }
        return switch (newSchoolStatus) {
            case SUSPENDED -> tenantStatus == TenantStatus.ACTIVE || tenantStatus == TenantStatus.PROVISIONED
                    ? Optional.of(TenantStatus.SUSPENDED) : Optional.empty();
            case ACTIVE -> tenantStatus == TenantStatus.SUSPENDED ? Optional.of(TenantStatus.ACTIVE) : Optional.empty();
            case DEACTIVATED -> tenantStatus == TenantStatus.ARCHIVED || tenantStatus == TenantStatus.DEACTIVATED
                    ? Optional.empty() : Optional.of(TenantStatus.DEACTIVATED);
            case ARCHIVED -> tenantStatus == TenantStatus.ARCHIVED ? Optional.empty() : Optional.of(TenantStatus.ARCHIVED);
            default -> Optional.empty();
        };
    }
}
