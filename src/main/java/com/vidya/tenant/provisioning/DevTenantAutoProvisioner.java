package com.vidya.tenant.provisioning;

import com.vidya.common.util.CodeGenerator;
import com.vidya.master.provisioning.entity.TenantProvisioning;
import com.vidya.master.provisioning.repository.TenantProvisioningRepository;
import com.vidya.master.school.entity.School;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.school.repository.SchoolRepository;
import com.vidya.master.tenant.entity.Tenant;
import com.vidya.master.tenant.entity.TenantStatus;
import com.vidya.master.tenant.repository.TenantRepository;
import com.vidya.tenant.registry.TenantRegistryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * <strong>DEV ONLY.</strong> At startup, gives every ACTIVE school its own tenant database, so a freshly
 * recreated {@code vidya_master} (and its seeded schools) is usable without running the onboarding workflow.
 *
 * <p>For each ACTIVE school:
 * <ol>
 *   <li>creates the {@link Tenant} row if missing (same shape as the onboarding workflow; tenant rows seeded by
 *       {@code db/seed/dev} keep their fixed code and database name);</li>
 *   <li>runs the normal {@link TenantProvisioningService} (create DB + user, tenant Flyway, initialization),
 *       resuming or retrying earlier attempts; every step is idempotent, so an existing tenant DB is reused;</li>
 *   <li>marks the tenant ACTIVE, links it to the school and evicts the registry cache.</li>
 * </ol>
 * Suspended, deactivated and archived tenants are left alone. A failure is logged and never stops startup.
 *
 * <p>Enabled only with the {@code dev} profile and {@code vidya.dev.tenant-auto-provision.enabled=true}.
 */
@Component
@Profile("dev")
@ConditionalOnProperty(name = "vidya.dev.tenant-auto-provision.enabled", havingValue = "true")
public class DevTenantAutoProvisioner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DevTenantAutoProvisioner.class);

    private static final Set<TenantStatus> LEFT_ALONE =
            EnumSet.of(TenantStatus.SUSPENDED, TenantStatus.DEACTIVATED, TenantStatus.ARCHIVED);

    private final SchoolRepository schoolRepository;
    private final TenantRepository tenantRepository;
    private final TenantProvisioningRepository provisioningRepository;
    private final TenantProvisioningService provisioningService;
    private final TenantRegistryService registryService;
    private final String tenantDbHost;
    private final int tenantDbPort;

    public DevTenantAutoProvisioner(SchoolRepository schoolRepository,
                                    TenantRepository tenantRepository,
                                    TenantProvisioningRepository provisioningRepository,
                                    TenantProvisioningService provisioningService,
                                    TenantRegistryService registryService,
                                    @Value("${vidya.provisioning.tenant-db.host:localhost}") String tenantDbHost,
                                    @Value("${vidya.provisioning.tenant-db.port:5432}") int tenantDbPort) {
        this.schoolRepository = schoolRepository;
        this.tenantRepository = tenantRepository;
        this.provisioningRepository = provisioningRepository;
        this.provisioningService = provisioningService;
        this.registryService = registryService;
        this.tenantDbHost = tenantDbHost;
        this.tenantDbPort = tenantDbPort;
    }

    @Override
    public void run(ApplicationArguments args) {
        log.warn("[DevTenantAutoProvisioner] DEV profile: provisioning tenant databases for ACTIVE schools");
        for (School school : schoolRepository.findAll()) {
            if (school.getStatus() != SchoolStatus.ACTIVE) {
                continue;
            }
            try {
                provision(school);
            } catch (Exception e) {
                log.error("[DevTenantAutoProvisioner] Could not provision school {}: {}",
                        school.getSchoolCode(), e.getMessage(), e);
            }
        }
    }

    void provision(School school) {
        Tenant tenant = tenantRepository.findBySchoolId(school.getId())
                .orElseGet(() -> createTenant(school));

        if (LEFT_ALONE.contains(tenant.getStatus())) {
            log.info("[DevTenantAutoProvisioner] Tenant {} of school {} is {}; left alone",
                    tenant.getTenantCode(), school.getSchoolCode(), tenant.getStatus());
            return;
        }

        if (tenant.getStatus() != TenantStatus.ACTIVE && tenant.getStatus() != TenantStatus.PROVISIONED) {
            Optional<TenantProvisioning> existing = provisioningRepository.findByTenantId(tenant.getId());
            if (existing.isPresent() && existing.get().isFailed()) {
                provisioningService.retryProvisioning(tenant.getId());
            } else {
                provisioningService.startProvisioning(tenant.getId());
            }
            provisioningService.executeProvisioning(tenant.getId());
            tenant = tenantRepository.findById(tenant.getId()).orElseThrow();
        }

        if (tenant.getStatus() != TenantStatus.ACTIVE) {
            tenant.markActive();
            tenant = tenantRepository.save(tenant);
        }
        if (school.getTenantId() == null) {
            school.setTenantId(tenant.getId());
            schoolRepository.save(school);
        }
        registryService.evictCache(tenant.getTenantCode());

        log.info("[DevTenantAutoProvisioner] School {} -> tenant {} (database {}) is ACTIVE",
                school.getSchoolCode(), tenant.getTenantCode(), tenant.getDatabaseName());
    }

    private Tenant createTenant(School school) {
        String tenantCode = CodeGenerator.tenantCode();
        Tenant tenant = Tenant.create(school.getId(), tenantCode, tenantDbHost, tenantDbPort,
                "vidya_tenant_" + tenantCode, "TENANT_DB_USER", "TENANT_DB_PASS");
        log.info("[DevTenantAutoProvisioner] Created tenant {} for school {}", tenantCode, school.getSchoolCode());
        return tenantRepository.save(tenant);
    }
}
