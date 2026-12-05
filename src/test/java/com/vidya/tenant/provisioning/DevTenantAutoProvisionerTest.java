package com.vidya.tenant.provisioning;

import com.vidya.master.provisioning.entity.TenantProvisioning;
import com.vidya.master.provisioning.repository.TenantProvisioningRepository;
import com.vidya.master.school.entity.School;
import com.vidya.master.school.entity.SchoolBoard;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.school.entity.SchoolType;
import com.vidya.master.school.repository.SchoolRepository;
import com.vidya.master.tenant.entity.Tenant;
import com.vidya.master.tenant.entity.TenantStatus;
import com.vidya.master.tenant.repository.TenantRepository;
import com.vidya.tenant.registry.TenantRegistryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DevTenantAutoProvisionerTest {

    @Mock private SchoolRepository schoolRepository;
    @Mock private TenantRepository tenantRepository;
    @Mock private TenantProvisioningRepository provisioningRepository;
    @Mock private TenantProvisioningService provisioningService;
    @Mock private TenantRegistryService registryService;

    private DevTenantAutoProvisioner provisioner;

    @BeforeEach
    void setUp() {
        provisioner = new DevTenantAutoProvisioner(schoolRepository, tenantRepository, provisioningRepository,
                provisioningService, registryService, "localhost", 5432);
        lenient().when(tenantRepository.save(any(Tenant.class))).thenAnswer(i -> {
            Tenant t = i.getArgument(0);
            if (t.getId() == null) {
                t.setId(UUID.randomUUID());
            }
            return t;
        });
    }

    private static School school(SchoolStatus status) {
        School s = new School("SCH-T1", "Test School", "Test School Legal", "REG-1", SchoolBoard.CBSE,
                SchoolType.ALL, "a@test.edu", "9999999999", null, status);
        s.setId(UUID.randomUUID());
        return s;
    }

    private static Tenant tenant(School school, TenantStatus status) {
        Tenant t = Tenant.create(school.getId(), "dhps0001", "localhost", 5432, "vidya_tenant_dhps0001",
                "TENANT_DB_USER", "TENANT_DB_PASS");
        t.setId(UUID.randomUUID());
        t.setStatus(status);
        return t;
    }

    @Test
    void seededTenantIsProvisionedActivatedAndLinked() {
        School school = school(SchoolStatus.ACTIVE);
        Tenant tenant = tenant(school, TenantStatus.CREATED);
        when(schoolRepository.findAll()).thenReturn(List.of(school));
        when(tenantRepository.findBySchoolId(school.getId())).thenReturn(Optional.of(tenant));
        when(provisioningRepository.findByTenantId(tenant.getId())).thenReturn(Optional.empty());
        when(tenantRepository.findById(tenant.getId())).thenAnswer(i -> {
            tenant.markProvisioned();
            return Optional.of(tenant);
        });

        provisioner.run(null);

        verify(provisioningService).startProvisioning(tenant.getId());
        verify(provisioningService).executeProvisioning(tenant.getId());
        assertThat(tenant.getStatus()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(school.getTenantId()).isEqualTo(tenant.getId());
        verify(registryService).evictCache("dhps0001");
    }

    @Test
    void activeSchoolWithoutTenantGetsANewTenant() {
        School school = school(SchoolStatus.ACTIVE);
        when(tenantRepository.findBySchoolId(school.getId())).thenReturn(Optional.empty());
        when(provisioningRepository.findByTenantId(any())).thenReturn(Optional.empty());
        java.util.concurrent.atomic.AtomicReference<Tenant> stored = new java.util.concurrent.atomic.AtomicReference<>();
        when(tenantRepository.save(any(Tenant.class))).thenAnswer(i -> {
            Tenant t = i.getArgument(0);
            if (t.getId() == null) {
                t.setId(UUID.randomUUID());
            }
            stored.set(t);
            return t;
        });
        when(tenantRepository.findById(any())).thenAnswer(i -> Optional.of(stored.get()));

        provisioner.provision(school);

        ArgumentCaptor<Tenant> saved = ArgumentCaptor.forClass(Tenant.class);
        verify(tenantRepository, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        Tenant created = saved.getAllValues().get(0);
        assertThat(created.getStatus()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(school.getTenantId()).isEqualTo(created.getId());
        assertThat(created.getSchoolId()).isEqualTo(school.getId());
        assertThat(created.getDatabaseName()).isEqualTo("vidya_tenant_" + created.getTenantCode());
        assertThat(created.getDatabaseUsernameRef()).isEqualTo("TENANT_DB_USER");
        assertThat(created.getDatabasePasswordRef()).isEqualTo("TENANT_DB_PASS");
        verify(provisioningService).startProvisioning(created.getId());
    }

    @Test
    void failedProvisioningIsRetried() {
        School school = school(SchoolStatus.ACTIVE);
        Tenant tenant = tenant(school, TenantStatus.PROVISIONING_FAILED);
        TenantProvisioning failed = TenantProvisioning.create(tenant.getId(), "PRV-1");
        failed.markFailed("boom");
        when(tenantRepository.findBySchoolId(school.getId())).thenReturn(Optional.of(tenant));
        when(provisioningRepository.findByTenantId(tenant.getId())).thenReturn(Optional.of(failed));
        when(tenantRepository.findById(tenant.getId())).thenReturn(Optional.of(tenant));

        provisioner.provision(school);

        verify(provisioningService).retryProvisioning(tenant.getId());
        verify(provisioningService, never()).startProvisioning(any());
        verify(provisioningService).executeProvisioning(tenant.getId());
    }

    @Test
    void activeTenantIsNotReprovisioned() {
        School school = school(SchoolStatus.ACTIVE);
        Tenant tenant = tenant(school, TenantStatus.ACTIVE);
        school.setTenantId(tenant.getId());
        when(tenantRepository.findBySchoolId(school.getId())).thenReturn(Optional.of(tenant));

        provisioner.provision(school);

        verify(provisioningService, never()).startProvisioning(any());
        verify(provisioningService, never()).executeProvisioning(any());
    }

    @Test
    void suspendedTenantAndInactiveSchoolsAreLeftAlone() {
        School active = school(SchoolStatus.ACTIVE);
        School draft = school(SchoolStatus.DRAFT);
        Tenant suspended = tenant(active, TenantStatus.SUSPENDED);
        when(schoolRepository.findAll()).thenReturn(List.of(active, draft));
        when(tenantRepository.findBySchoolId(active.getId())).thenReturn(Optional.of(suspended));

        provisioner.run(null);

        verify(tenantRepository, never()).findBySchoolId(draft.getId());
        verify(provisioningService, never()).executeProvisioning(any());
        assertThat(suspended.getStatus()).isEqualTo(TenantStatus.SUSPENDED);
    }

    @Test
    void oneFailingSchoolDoesNotStopTheOthersOrStartup() {
        School first = school(SchoolStatus.ACTIVE);
        School second = school(SchoolStatus.ACTIVE);
        Tenant t1 = tenant(first, TenantStatus.CREATED);
        Tenant t2 = tenant(second, TenantStatus.ACTIVE);
        when(schoolRepository.findAll()).thenReturn(List.of(first, second));
        when(tenantRepository.findBySchoolId(first.getId())).thenReturn(Optional.of(t1));
        when(tenantRepository.findBySchoolId(second.getId())).thenReturn(Optional.of(t2));
        when(provisioningRepository.findByTenantId(t1.getId())).thenReturn(Optional.empty());
        doThrow(new RuntimeException("db down")).when(provisioningService).executeProvisioning(t1.getId());

        provisioner.run(null);

        verify(registryService).evictCache(t2.getTenantCode());
    }
}
