package com.vidya.master.school.service;

import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.tenant.entity.TenantStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SchoolStatusPolicyTest {

    @Test
    void onlyTheApprovedTransitionsAreAllowed() {
        Set<String> allowed = Set.of("ACTIVE>SUSPENDED", "SUSPENDED>ACTIVE", "ACTIVE>DEACTIVATED",
                "SUSPENDED>DEACTIVATED", "DEACTIVATED>ARCHIVED");
        for (SchoolStatus from : SchoolStatus.values()) {
            for (SchoolStatus to : SchoolStatus.values()) {
                assertThat(SchoolStatusPolicy.isAllowed(from, to)).as(from + ">" + to)
                        .isEqualTo(allowed.contains(from + ">" + to));
            }
        }
        assertThat(SchoolStatusPolicy.isAllowed(null, SchoolStatus.ACTIVE)).isFalse();
        assertThat(SchoolStatusPolicy.isAllowed(SchoolStatus.ACTIVE, null)).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = SchoolStatus.class, names = {"DRAFT", "PENDING", "VERIFIED", "ARCHIVED"})
    void onboardingAndArchivedStatusesCannotBeChangedHere(SchoolStatus from) {
        assertThat(SchoolStatusPolicy.allowedTargets(from)).isEmpty();
    }

    @Test
    void suspensionSuspendsAnActiveOrProvisionedTenantOnly() {
        assertThat(SchoolStatusPolicy.tenantStatusFor(SchoolStatus.SUSPENDED, TenantStatus.ACTIVE)).contains(TenantStatus.SUSPENDED);
        assertThat(SchoolStatusPolicy.tenantStatusFor(SchoolStatus.SUSPENDED, TenantStatus.PROVISIONED)).contains(TenantStatus.SUSPENDED);
        assertThat(SchoolStatusPolicy.tenantStatusFor(SchoolStatus.SUSPENDED, TenantStatus.PROVISIONING)).isEmpty();
    }

    @Test
    void reactivationOnlyLiftsASuspension() {
        assertThat(SchoolStatusPolicy.tenantStatusFor(SchoolStatus.ACTIVE, TenantStatus.SUSPENDED)).contains(TenantStatus.ACTIVE);
        for (TenantStatus other : EnumSet.complementOf(EnumSet.of(TenantStatus.SUSPENDED))) {
            assertThat(SchoolStatusPolicy.tenantStatusFor(SchoolStatus.ACTIVE, other)).as(other.name()).isEmpty();
        }
    }

    @Test
    void deactivationAndArchivingFollowTheSchool() {
        assertThat(SchoolStatusPolicy.tenantStatusFor(SchoolStatus.DEACTIVATED, TenantStatus.ACTIVE)).contains(TenantStatus.DEACTIVATED);
        assertThat(SchoolStatusPolicy.tenantStatusFor(SchoolStatus.DEACTIVATED, TenantStatus.SUSPENDED)).contains(TenantStatus.DEACTIVATED);
        assertThat(SchoolStatusPolicy.tenantStatusFor(SchoolStatus.ARCHIVED, TenantStatus.DEACTIVATED)).contains(TenantStatus.ARCHIVED);
        assertThat(SchoolStatusPolicy.tenantStatusFor(SchoolStatus.ARCHIVED, TenantStatus.ARCHIVED)).isEmpty();
        assertThat(SchoolStatusPolicy.tenantStatusFor(SchoolStatus.SUSPENDED, null)).isEqualTo(Optional.empty());
    }
}
