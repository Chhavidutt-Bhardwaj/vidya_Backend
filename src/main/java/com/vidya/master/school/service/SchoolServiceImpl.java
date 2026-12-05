package com.vidya.master.school.service;

import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.master.audit.service.AdminAuditService;
import com.vidya.master.audit.service.AdminAuditService.Action;
import com.vidya.master.school.dto.SchoolTenantSummary;
import com.vidya.master.tenant.entity.Tenant;
import com.vidya.tenant.registry.TenantRegistryService;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.common.util.CodeGenerator;
import com.vidya.master.onboarding.repository.SchoolOnboardingRepository;
import com.vidya.master.school.dto.CreateBranchRequest;
import com.vidya.master.school.dto.CreateSchoolRequest;
import com.vidya.master.school.dto.MasterStatsResponse;
import com.vidya.master.school.dto.SchoolBranchResponse;
import com.vidya.master.school.dto.SchoolResponse;
import com.vidya.master.school.dto.UpdateBranchRequest;
import com.vidya.master.school.dto.UpdateSchoolRequest;
import com.vidya.master.school.entity.School;
import com.vidya.master.school.entity.SchoolBoard;
import com.vidya.master.school.entity.SchoolBranch;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.school.mapper.SchoolMapper;
import com.vidya.master.school.repository.SchoolBranchRepository;
import com.vidya.master.school.repository.SchoolRepository;
import com.vidya.master.tenant.entity.TenantStatus;
import com.vidya.master.tenant.repository.TenantRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Implementation of {@link SchoolService} managing schools and multi-branch campuses
 * in the Master Database.
 */
@Service
@Slf4j
@RequiredArgsConstructor
@Transactional(transactionManager = "masterTransactionManager")
public class SchoolServiceImpl implements SchoolService {

    private final SchoolRepository schoolRepository;
    private final SchoolBranchRepository schoolBranchRepository;
    private final SchoolMapper schoolMapper;
    private final TenantRepository tenantRepository;
    private final SchoolOnboardingRepository schoolOnboardingRepository;
    private final TenantRegistryService tenantRegistryService;
    private final AdminAuditService auditService;

    @Override
    public SchoolResponse createSchool(CreateSchoolRequest request) {
        log.info("Creating school: [{}] with email: [{}]", request.schoolName(), request.email());

        if (schoolRepository.existsByEmailIgnoreCase(request.email())) {
            throw new DuplicateResourceException("School", "email", request.email());
        }

        String schoolCode = generateUniqueSchoolCode();

        School school = new School(
                schoolCode,
                request.schoolName().trim(),
                request.legalName(),
                request.registrationNumber(),
                request.board(),
                request.schoolType(),
                request.email().trim().toLowerCase(),
                request.phone(),
                request.website(),
                SchoolStatus.DRAFT
        );

        School savedSchool = schoolRepository.save(school);

        SchoolBranch mainBranch = null;
        if (request.mainBranch() != null) {
            String branchCode = generateUniqueBranchCode();
            mainBranch = new SchoolBranch(
                    savedSchool,
                    branchCode,
                    request.mainBranch().branchName().trim(),
                    true,
                    request.mainBranch().addressLine1(),
                    request.mainBranch().addressLine2(),
                    request.mainBranch().city(),
                    request.mainBranch().state(),
                    request.mainBranch().pincode(),
                    request.mainBranch().country(),
                    request.mainBranch().contactEmail(),
                    request.mainBranch().contactPhone()
            );
            savedSchool.addBranch(mainBranch);
            mainBranch = schoolBranchRepository.save(mainBranch);
        }

        log.info("School created with ID: [{}] and code: [{}]", savedSchool.getId(), savedSchool.getSchoolCode());
        return schoolMapper.toResponse(savedSchool, mainBranch != null ? 1L : 0L, mainBranch);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public SchoolResponse getSchoolById(UUID id) {
        School school = findSchoolOrThrow(id);
        long branchCount = schoolBranchRepository.countBySchoolId(id);
        SchoolBranch mainBranch = schoolBranchRepository.findBySchoolIdAndMainBranchTrue(id).orElse(null);
        return schoolMapper.toResponse(school, branchCount, mainBranch);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public SchoolResponse getSchoolByCode(String code) {
        School school = schoolRepository.findBySchoolCode(code)
                .orElseThrow(() -> new ResourceNotFoundException("School", code));
        long branchCount = schoolBranchRepository.countBySchoolId(school.getId());
        SchoolBranch mainBranch = schoolBranchRepository.findBySchoolIdAndMainBranchTrue(school.getId()).orElse(null);
        return schoolMapper.toResponse(school, branchCount, mainBranch);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public SchoolResponse getSchoolByTenantId(UUID tenantId) {
        School school = schoolRepository.findByTenantId(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("School with tenantId", tenantId));
        long branchCount = schoolBranchRepository.countBySchoolId(school.getId());
        SchoolBranch mainBranch = schoolBranchRepository.findBySchoolIdAndMainBranchTrue(school.getId()).orElse(null);
        return schoolMapper.toResponse(school, branchCount, mainBranch);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Page<SchoolResponse> getAllSchools(Pageable pageable, SchoolStatus status, SchoolBoard board, String search) {
        String cleanSearch = (search != null && !search.isBlank()) ? search.trim() : null;
        Page<School> page;
        if (status == null && board == null && cleanSearch == null) {
            page = schoolRepository.findAll(pageable);
        } else {
            page = schoolRepository.findWithFilters(status, board, cleanSearch, pageable);
        }
        if (page.isEmpty()) {
            return page.map(sch -> schoolMapper.toResponse(sch, 0L, null));
        }
        // Branch counts and main branches for the whole page in two queries (no per-school queries).
        List<UUID> ids = page.getContent().stream().map(School::getId).toList();
        Map<UUID, Long> branchCounts = new HashMap<>();
        for (Object[] row : schoolBranchRepository.countBySchoolIds(ids)) {
            branchCounts.put((UUID) row[0], (Long) row[1]);
        }
        Map<UUID, SchoolBranch> mainBranches = schoolBranchRepository.findMainBranchesBySchoolIds(ids).stream()
                .collect(Collectors.toMap(b -> b.getSchool().getId(), Function.identity(), (a, b) -> a));
        return page.map(sch -> schoolMapper.toResponse(sch, branchCounts.getOrDefault(sch.getId(), 0L),
                mainBranches.get(sch.getId())));
    }

    @Override
    public SchoolResponse updateSchool(UUID id, UpdateSchoolRequest request) {
        log.info("Updating school: [{}]", id);
        School school = findSchoolOrThrow(id);

        if (schoolRepository.existsByEmailIgnoreCaseAndIdNot(request.email().trim(), id)) {
            throw new DuplicateResourceException("School", "email", request.email());
        }

        school.setSchoolName(request.schoolName().trim());
        school.setLegalName(request.legalName());
        school.setRegistrationNumber(request.registrationNumber());
        school.setBoard(request.board());
        school.setSchoolType(request.schoolType());
        school.setEmail(request.email().trim().toLowerCase());
        school.setPhone(request.phone());
        school.setWebsite(request.website());

        School updated = schoolRepository.save(school);
        auditService.record("SCHOOL", id, Action.UPDATE, null,
                AdminAuditService.values("schoolCode", school.getSchoolCode(), "change", "Core details updated"));
        long branchCount = schoolBranchRepository.countBySchoolId(id);
        SchoolBranch mainBranch = schoolBranchRepository.findBySchoolIdAndMainBranchTrue(id).orElse(null);
        return schoolMapper.toResponse(updated, branchCount, mainBranch);
    }

    @Override
    public SchoolResponse changeSchoolStatus(UUID id, SchoolStatus newStatus) {
        return changeSchoolStatus(id, newStatus, null);
    }

    @Override
    public SchoolResponse changeSchoolStatus(UUID id, SchoolStatus newStatus, String reason) {
        School school = findSchoolOrThrow(id);
        SchoolStatus previous = school.getStatus();
        if (!SchoolStatusPolicy.isAllowed(previous, newStatus)) {
            throw new InvalidStateTransitionException("School", String.valueOf(previous), String.valueOf(newStatus));
        }
        log.info("Changing school [{}] status from [{}] to [{}]", school.getSchoolCode(), previous, newStatus);
        school.setStatus(newStatus);
        School updated = schoolRepository.save(school);

        // The tenant decides whether school users can reach their data: change it in the same transaction.
        TenantStatus tenantBefore = null;
        TenantStatus tenantAfter = null;
        Optional<Tenant> tenant = tenantRepository.findBySchoolId(id);
        if (tenant.isPresent()) {
            Tenant t = tenant.get();
            tenantBefore = t.getStatus();
            Optional<TenantStatus> target = SchoolStatusPolicy.tenantStatusFor(newStatus, tenantBefore);
            if (target.isPresent()) {
                applyTenantStatus(t, target.get());
                tenantRepository.save(t);
                evictTenantCacheAfterCommit(t.getTenantCode());
            }
            tenantAfter = t.getStatus();
        }

        auditService.record("SCHOOL", id, Action.STATUS_CHANGE,
                AdminAuditService.values("schoolCode", school.getSchoolCode(), "status", previous,
                        "tenantStatus", tenantBefore),
                AdminAuditService.values("schoolCode", school.getSchoolCode(), "status", newStatus,
                        "tenantStatus", tenantAfter, "reason", blankToNull(reason)));

        long branchCount = schoolBranchRepository.countBySchoolId(id);
        SchoolBranch mainBranch = schoolBranchRepository.findBySchoolIdAndMainBranchTrue(id).orElse(null);
        return schoolMapper.toResponse(updated, branchCount, mainBranch);
    }

    private static void applyTenantStatus(Tenant tenant, TenantStatus target) {
        switch (target) {
            case SUSPENDED -> tenant.markSuspended();
            case ACTIVE -> {
                tenant.markActive();
                tenant.setSuspendedAt(null);
            }
            default -> tenant.setStatus(target);
        }
    }

    /** The tenant registry is cached in Redis: drop the entry once the new status is committed. */
    private void evictTenantCacheAfterCommit(String tenantCode) {
        if (tenantCode == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    tenantRegistryService.evictCache(tenantCode);
                }
            });
        } else {
            tenantRegistryService.evictCache(tenantCode);
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Map<SchoolStatus, Long> countSchoolsByStatus() {
        Map<SchoolStatus, Long> counts = new EnumMap<>(SchoolStatus.class);
        for (Object[] row : schoolRepository.countGroupedByStatus()) {
            if (row[0] != null) {
                counts.put((SchoolStatus) row[0], (Long) row[1]);
            }
        }
        return counts;
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Optional<SchoolTenantSummary> findTenantSummary(UUID schoolId) {
        return tenantRepository.findBySchoolId(schoolId)
                .map(t -> new SchoolTenantSummary(t.getTenantCode(), t.getStatus(), t.getProvisionedAt(), t.getSuspendedAt()));
    }

    @Override
    public SchoolResponse linkTenant(UUID schoolId, UUID tenantId) {
        log.info("Linking tenant [{}] to school [{}]", tenantId, schoolId);
        School school = findSchoolOrThrow(schoolId);
        school.setTenantId(tenantId);
        School updated = schoolRepository.save(school);
        long branchCount = schoolBranchRepository.countBySchoolId(schoolId);
        SchoolBranch mainBranch = schoolBranchRepository.findBySchoolIdAndMainBranchTrue(schoolId).orElse(null);
        return schoolMapper.toResponse(updated, branchCount, mainBranch);
    }

    @Override
    public SchoolBranchResponse addBranch(UUID schoolId, CreateBranchRequest request) {
        log.info("Adding branch [{}] to school [{}]", request.branchName(), schoolId);
        School school = findSchoolOrThrow(schoolId);

        if (request.isMainBranch()) {
            schoolBranchRepository.findBySchoolIdAndMainBranchTrue(schoolId).ifPresent(prev -> {
                prev.setMainBranch(false);
                schoolBranchRepository.save(prev);
            });
        }

        String branchCode = generateUniqueBranchCode();
        SchoolBranch branch = new SchoolBranch(
                school,
                branchCode,
                request.branchName().trim(),
                request.isMainBranch(),
                request.addressLine1(),
                request.addressLine2(),
                request.city(),
                request.state(),
                request.pincode(),
                request.country(),
                request.contactEmail(),
                request.contactPhone()
        );

        SchoolBranch saved = schoolBranchRepository.save(branch);
        log.info("Branch created with ID: [{}] and code: [{}]", saved.getId(), saved.getBranchCode());
        auditService.record("SCHOOL_BRANCH", saved.getId(), Action.CREATE, null,
                AdminAuditService.values("schoolCode", school.getSchoolCode(), "branchCode", saved.getBranchCode()));
        return schoolMapper.toBranchResponse(saved);
    }

    @Override
    public SchoolBranchResponse updateBranch(UUID schoolId, UUID branchId, UpdateBranchRequest request) {
        log.info("Updating branch [{}] for school [{}]", branchId, schoolId);
        findSchoolOrThrow(schoolId);

        SchoolBranch branch = schoolBranchRepository.findById(branchId)
                .orElseThrow(() -> new ResourceNotFoundException("SchoolBranch", branchId));

        if (!branch.getSchool().getId().equals(schoolId)) {
            throw new ResourceNotFoundException("SchoolBranch", branchId);
        }

        if (request.isMainBranch() && !branch.isMainBranch()) {
            schoolBranchRepository.findBySchoolIdAndMainBranchTrue(schoolId).ifPresent(prev -> {
                prev.setMainBranch(false);
                schoolBranchRepository.save(prev);
            });
        }

        branch.setBranchName(request.branchName().trim());
        branch.setMainBranch(request.isMainBranch());
        branch.setAddressLine1(request.addressLine1());
        branch.setAddressLine2(request.addressLine2());
        branch.setCity(request.city());
        branch.setState(request.state());
        branch.setPincode(request.pincode());
        if (request.country() != null && !request.country().isBlank()) {
            branch.setCountry(request.country());
        }
        branch.setContactEmail(request.contactEmail());
        branch.setContactPhone(request.contactPhone());
        if (request.status() != null) {
            branch.setStatus(request.status());
        }

        SchoolBranch updated = schoolBranchRepository.save(branch);
        auditService.record("SCHOOL_BRANCH", branchId, Action.UPDATE, null,
                AdminAuditService.values("branchCode", branch.getBranchCode(), "status", updated.getStatus()));
        return schoolMapper.toBranchResponse(updated);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Page<SchoolBranchResponse> getSchoolBranches(UUID schoolId, Pageable pageable) {
        findSchoolOrThrow(schoolId);
        Page<SchoolBranch> branches = schoolBranchRepository.findBySchoolId(schoolId, pageable);
        return branches.map(schoolMapper::toBranchResponse);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Optional<SchoolBranchResponse> findBranchByCode(UUID schoolId, String branchCode) {
        if (branchCode == null || branchCode.isBlank()) {
            return Optional.empty();
        }
        return schoolBranchRepository.findBySchoolIdAndBranchCode(schoolId, branchCode)
                .map(schoolMapper::toBranchResponse);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public SchoolBranchResponse getBranchById(UUID schoolId, UUID branchId) {
        findSchoolOrThrow(schoolId);
        SchoolBranch branch = schoolBranchRepository.findById(branchId)
                .orElseThrow(() -> new ResourceNotFoundException("SchoolBranch", branchId));

        if (!branch.getSchool().getId().equals(schoolId)) {
            throw new ResourceNotFoundException("SchoolBranch", branchId);
        }

        return schoolMapper.toBranchResponse(branch);
    }

    private School findSchoolOrThrow(UUID id) {
        return schoolRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("School", id));
    }

    private String generateUniqueSchoolCode() {
        String code;
        int attempts = 0;
        do {
            code = CodeGenerator.schoolCode();
            attempts++;
            if (attempts > 10) {
                throw new IllegalStateException("Failed to generate unique school code after 10 attempts");
            }
        } while (schoolRepository.existsBySchoolCode(code));
        return code;
    }

    private String generateUniqueBranchCode() {
        String code;
        int attempts = 0;
        do {
            code = CodeGenerator.branchCode();
            attempts++;
            if (attempts > 10) {
                throw new IllegalStateException("Failed to generate unique branch code after 10 attempts");
            }
        } while (schoolBranchRepository.findByBranchCode(code).isPresent());
        return code;
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public MasterStatsResponse getMasterStats() {
        long totalSchools = schoolRepository.count();
        long activeSchools = schoolRepository.countByStatus(SchoolStatus.ACTIVE);
        long draftSchools = schoolRepository.countByStatus(SchoolStatus.DRAFT);
        long suspendedSchools = schoolRepository.countByStatus(SchoolStatus.SUSPENDED);
        long totalBranches = schoolBranchRepository.count();
        long totalTenants = tenantRepository.count();
        long activeTenants = tenantRepository.countByStatus(TenantStatus.ACTIVE);
        long totalOnboardings = schoolOnboardingRepository.count();

        return new MasterStatsResponse(
                totalSchools,
                activeSchools,
                draftSchools,
                suspendedSchools,
                totalBranches,
                totalTenants,
                activeTenants,
                totalOnboardings
        );
    }
}
