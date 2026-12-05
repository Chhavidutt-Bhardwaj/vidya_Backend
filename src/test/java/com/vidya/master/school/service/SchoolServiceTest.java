package com.vidya.master.school.service;

import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.master.onboarding.repository.SchoolOnboardingRepository;
import com.vidya.master.school.dto.CreateBranchRequest;
import com.vidya.master.school.dto.CreateSchoolRequest;
import com.vidya.master.school.dto.MasterStatsResponse;
import com.vidya.master.school.dto.SchoolBranchResponse;
import com.vidya.master.school.dto.SchoolResponse;
import com.vidya.master.school.dto.UpdateBranchRequest;
import com.vidya.master.school.dto.UpdateSchoolRequest;
import com.vidya.master.school.entity.BranchStatus;
import com.vidya.master.school.entity.School;
import com.vidya.master.school.entity.SchoolBoard;
import com.vidya.master.school.entity.SchoolBranch;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.school.entity.SchoolType;
import com.vidya.master.school.mapper.SchoolMapper;
import com.vidya.master.school.repository.SchoolBranchRepository;
import com.vidya.master.school.repository.SchoolRepository;
import com.vidya.master.tenant.entity.TenantStatus;
import com.vidya.master.tenant.repository.TenantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SchoolServiceTest {

    @Mock
    private SchoolRepository schoolRepository;

    @Mock
    private SchoolBranchRepository schoolBranchRepository;

    @Mock
    private TenantRepository tenantRepository;

    @Mock
    private SchoolOnboardingRepository schoolOnboardingRepository;

    @Mock
    private com.vidya.tenant.registry.TenantRegistryService tenantRegistryService;

    @Mock
    private com.vidya.master.audit.service.AdminAuditService auditService;

    @Spy
    private SchoolMapper schoolMapper = new SchoolMapper();

    @InjectMocks
    private SchoolServiceImpl schoolService;

    private School sampleSchool;
    private SchoolBranch sampleBranch;
    private UUID schoolId;
    private UUID branchId;

    @BeforeEach
    void setUp() {
        schoolId = UUID.randomUUID();
        branchId = UUID.randomUUID();

        sampleSchool = new School(
                "SCH-12345678",
                "Delhi Public Academy",
                "Delhi Public Academy Trust",
                "REG-987654",
                SchoolBoard.CBSE,
                SchoolType.SENIOR_SECONDARY,
                "principal@dpa.edu.in",
                "+919876543210",
                "https://dpa.edu.in",
                SchoolStatus.ACTIVE
        );
        sampleSchool.setId(schoolId);

        sampleBranch = new SchoolBranch(
                sampleSchool,
                "BRN-12345678",
                "Main Campus",
                true,
                "Sector 12",
                "Near City Center",
                "Dwarka",
                "Delhi",
                "110075",
                "India",
                "dwarka@dpa.edu.in",
                "+919876543210"
        );
        sampleBranch.setId(branchId);
    }

    @Test
    @DisplayName("createSchool should register school and optional main branch")
    void createSchool_Success() {
        CreateBranchRequest branchReq = new CreateBranchRequest(
                "Main Campus", true, "Sector 12", null, "Dwarka", "Delhi", "110075", "India", "branch@dpa.edu.in", "+919999999999");

        CreateSchoolRequest request = new CreateSchoolRequest(
                "Greenwood High", "Greenwood Education Trust", "REG-12345",
                SchoolBoard.ICSE, SchoolType.ALL, "admin@greenwood.edu.in", "+919999999999", "https://greenwood.edu.in", branchReq);

        when(schoolRepository.existsByEmailIgnoreCase(request.email())).thenReturn(false);
        when(schoolRepository.existsBySchoolCode(any())).thenReturn(false);
        when(schoolRepository.save(any(School.class))).thenAnswer(inv -> {
            School s = inv.getArgument(0);
            s.setId(UUID.randomUUID());
            return s;
        });
        when(schoolBranchRepository.findByBranchCode(any())).thenReturn(Optional.empty());
        when(schoolBranchRepository.save(any(SchoolBranch.class))).thenAnswer(inv -> {
            SchoolBranch b = inv.getArgument(0);
            b.setId(UUID.randomUUID());
            return b;
        });

        SchoolResponse response = schoolService.createSchool(request);

        assertThat(response).isNotNull();
        assertThat(response.schoolName()).isEqualTo("Greenwood High");
        assertThat(response.board()).isEqualTo(SchoolBoard.ICSE);
        assertThat(response.status()).isEqualTo(SchoolStatus.DRAFT);
        assertThat(response.mainBranch()).isNotNull();
        verify(schoolRepository).save(any(School.class));
        verify(schoolBranchRepository).save(any(SchoolBranch.class));
    }

    @Test
    @DisplayName("createSchool with duplicate email should throw DuplicateResourceException")
    void createSchool_DuplicateEmail_ThrowsException() {
        CreateSchoolRequest request = new CreateSchoolRequest(
                "Greenwood High", null, null, null, null, "admin@greenwood.edu.in", null, null, null);

        when(schoolRepository.existsByEmailIgnoreCase(request.email())).thenReturn(true);

        assertThatThrownBy(() -> schoolService.createSchool(request))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("admin@greenwood.edu.in");
    }

    @Test
    @DisplayName("getSchoolById should return school with branch info")
    void getSchoolById_Success() {
        when(schoolRepository.findById(schoolId)).thenReturn(Optional.of(sampleSchool));
        when(schoolBranchRepository.countBySchoolId(schoolId)).thenReturn(1L);
        when(schoolBranchRepository.findBySchoolIdAndMainBranchTrue(schoolId)).thenReturn(Optional.of(sampleBranch));

        SchoolResponse response = schoolService.getSchoolById(schoolId);

        assertThat(response).isNotNull();
        assertThat(response.schoolCode()).isEqualTo("SCH-12345678");
        assertThat(response.branchCount()).isEqualTo(1L);
        assertThat(response.mainBranch()).isNotNull();
        assertThat(response.mainBranch().branchName()).isEqualTo("Main Campus");
    }

    @Test
    @DisplayName("getSchoolById with unknown id should throw ResourceNotFoundException")
    void getSchoolById_NotFound_ThrowsException() {
        UUID unknownId = UUID.randomUUID();
        when(schoolRepository.findById(unknownId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> schoolService.getSchoolById(unknownId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("getSchoolByCode should return school when code exists")
    void getSchoolByCode_Success() {
        when(schoolRepository.findBySchoolCode("SCH-12345678")).thenReturn(Optional.of(sampleSchool));
        when(schoolBranchRepository.countBySchoolId(schoolId)).thenReturn(1L);
        when(schoolBranchRepository.findBySchoolIdAndMainBranchTrue(schoolId)).thenReturn(Optional.of(sampleBranch));

        SchoolResponse response = schoolService.getSchoolByCode("SCH-12345678");

        assertThat(response).isNotNull();
        assertThat(response.id()).isEqualTo(schoolId);
    }

    @Test
    @DisplayName("getAllSchools should return paged results")
    void getAllSchools_Success() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<School> page = new PageImpl<>(List.of(sampleSchool), pageable, 1);

        when(schoolRepository.findWithFilters(eq(SchoolStatus.ACTIVE), eq(SchoolBoard.CBSE), eq("Delhi"), eq(pageable)))
                .thenReturn(page);
        when(schoolBranchRepository.countBySchoolIds(List.of(schoolId))).thenReturn(List.<Object[]>of(new Object[]{schoolId, 1L}));
        when(schoolBranchRepository.findMainBranchesBySchoolIds(List.of(schoolId))).thenReturn(List.of(sampleBranch));

        Page<SchoolResponse> result = schoolService.getAllSchools(pageable, SchoolStatus.ACTIVE, SchoolBoard.CBSE, "Delhi");

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).schoolName()).isEqualTo("Delhi Public Academy");
        assertThat(result.getContent().get(0).branchCount()).isEqualTo(1L);
        assertThat(result.getContent().get(0).mainBranch().branchCode()).isEqualTo("BRN-12345678");
        // No per-school queries: counts and main branches come from the two batched queries.
        org.mockito.Mockito.verify(schoolBranchRepository, org.mockito.Mockito.never()).countBySchoolId(any());
        org.mockito.Mockito.verify(schoolBranchRepository, org.mockito.Mockito.never()).findBySchoolIdAndMainBranchTrue(any());
    }

    @Test
    @DisplayName("getAllSchools with no filters should use findAll")
    void getAllSchools_NoFilters_UsesFindAll() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<School> page = new PageImpl<>(List.of(sampleSchool), pageable, 1);

        when(schoolRepository.findAll(eq(pageable))).thenReturn(page);
        when(schoolBranchRepository.countBySchoolIds(List.of(schoolId))).thenReturn(List.<Object[]>of(new Object[]{schoolId, 1L}));
        when(schoolBranchRepository.findMainBranchesBySchoolIds(List.of(schoolId))).thenReturn(List.of(sampleBranch));

        Page<SchoolResponse> result = schoolService.getAllSchools(pageable, null, null, null);

        assertThat(result.getContent()).hasSize(1);
        verify(schoolRepository).findAll(pageable);
    }

    @Test
    @DisplayName("getMasterStats should aggregate platform statistics")
    void getMasterStats_Success() {
        when(schoolRepository.count()).thenReturn(20L);
        when(schoolRepository.countByStatus(SchoolStatus.ACTIVE)).thenReturn(15L);
        when(schoolRepository.countByStatus(SchoolStatus.DRAFT)).thenReturn(3L);
        when(schoolRepository.countByStatus(SchoolStatus.SUSPENDED)).thenReturn(2L);
        when(schoolBranchRepository.count()).thenReturn(25L);
        when(tenantRepository.count()).thenReturn(15L);
        when(tenantRepository.countByStatus(TenantStatus.ACTIVE)).thenReturn(14L);
        when(schoolOnboardingRepository.count()).thenReturn(30L);

        MasterStatsResponse stats = schoolService.getMasterStats();

        assertThat(stats).isNotNull();
        assertThat(stats.totalSchools()).isEqualTo(20L);
        assertThat(stats.activeSchools()).isEqualTo(15L);
        assertThat(stats.draftSchools()).isEqualTo(3L);
        assertThat(stats.suspendedSchools()).isEqualTo(2L);
        assertThat(stats.totalBranches()).isEqualTo(25L);
        assertThat(stats.totalTenants()).isEqualTo(15L);
        assertThat(stats.activeTenants()).isEqualTo(14L);
        assertThat(stats.totalOnboardings()).isEqualTo(30L);
    }

    @Test
    @DisplayName("updateSchool should update details")
    void updateSchool_Success() {
        UpdateSchoolRequest request = new UpdateSchoolRequest(
                "Updated Academy Name", "New Legal Name", "REG-999",
                SchoolBoard.IB, SchoolType.ALL, "newemail@dpa.edu.in", "+919999999999", "https://newdpa.edu.in");

        when(schoolRepository.findById(schoolId)).thenReturn(Optional.of(sampleSchool));
        when(schoolRepository.existsByEmailIgnoreCaseAndIdNot("newemail@dpa.edu.in", schoolId)).thenReturn(false);
        when(schoolRepository.save(any(School.class))).thenReturn(sampleSchool);
        when(schoolBranchRepository.countBySchoolId(schoolId)).thenReturn(1L);
        when(schoolBranchRepository.findBySchoolIdAndMainBranchTrue(schoolId)).thenReturn(Optional.of(sampleBranch));

        SchoolResponse response = schoolService.updateSchool(schoolId, request);

        assertThat(response).isNotNull();
        assertThat(sampleSchool.getSchoolName()).isEqualTo("Updated Academy Name");
        assertThat(sampleSchool.getBoard()).isEqualTo(SchoolBoard.IB);
    }

    @Test
    @DisplayName("changeSchoolStatus should change status and save")
    void changeSchoolStatus_Success() {
        when(schoolRepository.findById(schoolId)).thenReturn(Optional.of(sampleSchool));
        when(schoolRepository.save(any(School.class))).thenReturn(sampleSchool);
        when(schoolBranchRepository.countBySchoolId(schoolId)).thenReturn(1L);
        when(schoolBranchRepository.findBySchoolIdAndMainBranchTrue(schoolId)).thenReturn(Optional.of(sampleBranch));

        SchoolResponse response = schoolService.changeSchoolStatus(schoolId, SchoolStatus.SUSPENDED);

        assertThat(response).isNotNull();
        assertThat(sampleSchool.getStatus()).isEqualTo(SchoolStatus.SUSPENDED);
    }

    private com.vidya.master.tenant.entity.Tenant tenant(com.vidya.master.tenant.entity.TenantStatus status) throws Exception {
        var ctor = com.vidya.master.tenant.entity.Tenant.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        com.vidya.master.tenant.entity.Tenant t = ctor.newInstance();
        t.setTenantCode("tenant_dpa");
        t.setStatus(status);
        return t;
    }

    @Test
    @DisplayName("Suspending a school suspends its tenant, evicts the registry cache and is audited")
    void suspendSuspendsTenant() throws Exception {
        var t = tenant(com.vidya.master.tenant.entity.TenantStatus.ACTIVE);
        when(schoolRepository.findById(schoolId)).thenReturn(Optional.of(sampleSchool));
        when(schoolRepository.save(any(School.class))).thenReturn(sampleSchool);
        when(tenantRepository.findBySchoolId(schoolId)).thenReturn(Optional.of(t));

        schoolService.changeSchoolStatus(schoolId, SchoolStatus.SUSPENDED, "Unpaid invoices");

        assertThat(sampleSchool.getStatus()).isEqualTo(SchoolStatus.SUSPENDED);
        assertThat(t.getStatus()).isEqualTo(com.vidya.master.tenant.entity.TenantStatus.SUSPENDED);
        assertThat(t.getSuspendedAt()).isNotNull();
        verify(tenantRepository).save(t);
        verify(tenantRegistryService).evictCache("tenant_dpa"); // no transaction in a unit test: evicted at once
        verify(auditService).record(eq("SCHOOL"), eq(schoolId),
                eq(com.vidya.master.audit.service.AdminAuditService.Action.STATUS_CHANGE), any(), any());
    }

    @Test
    @DisplayName("Reactivating restores a suspended tenant")
    void reactivateRestoresTenant() throws Exception {
        sampleSchool.setStatus(SchoolStatus.SUSPENDED);
        var t = tenant(com.vidya.master.tenant.entity.TenantStatus.SUSPENDED);
        t.setSuspendedAt(java.time.Instant.now());
        when(schoolRepository.findById(schoolId)).thenReturn(Optional.of(sampleSchool));
        when(schoolRepository.save(any(School.class))).thenReturn(sampleSchool);
        when(tenantRepository.findBySchoolId(schoolId)).thenReturn(Optional.of(t));

        schoolService.changeSchoolStatus(schoolId, SchoolStatus.ACTIVE, null);

        assertThat(t.getStatus()).isEqualTo(com.vidya.master.tenant.entity.TenantStatus.ACTIVE);
        assertThat(t.getSuspendedAt()).isNull();
    }

    @Test
    @DisplayName("Reactivating never activates a tenant that is not suspended")
    void reactivateLeavesProvisioningTenant() throws Exception {
        sampleSchool.setStatus(SchoolStatus.SUSPENDED);
        var t = tenant(com.vidya.master.tenant.entity.TenantStatus.PROVISIONING);
        when(schoolRepository.findById(schoolId)).thenReturn(Optional.of(sampleSchool));
        when(schoolRepository.save(any(School.class))).thenReturn(sampleSchool);
        when(tenantRepository.findBySchoolId(schoolId)).thenReturn(Optional.of(t));

        schoolService.changeSchoolStatus(schoolId, SchoolStatus.ACTIVE, null);

        assertThat(t.getStatus()).isEqualTo(com.vidya.master.tenant.entity.TenantStatus.PROVISIONING);
        org.mockito.Mockito.verify(tenantRepository, org.mockito.Mockito.never()).save(any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"DRAFT,ACTIVE", "ACTIVE,ARCHIVED", "ACTIVE,ACTIVE", "DEACTIVATED,ACTIVE",
            "ARCHIVED,ACTIVE", "ACTIVE,DRAFT", "PENDING,VERIFIED"})
    @DisplayName("Changes outside the policy are refused and change nothing")
    void refusedTransitions(SchoolStatus from, SchoolStatus to) {
        sampleSchool.setStatus(from);
        when(schoolRepository.findById(schoolId)).thenReturn(Optional.of(sampleSchool));

        assertThatThrownBy(() -> schoolService.changeSchoolStatus(schoolId, to, null))
                .isInstanceOf(com.vidya.common.exception.InvalidStateTransitionException.class);
        assertThat(sampleSchool.getStatus()).isEqualTo(from);
        org.mockito.Mockito.verify(schoolRepository, org.mockito.Mockito.never()).save(any());
        org.mockito.Mockito.verifyNoInteractions(tenantRepository, auditService);
    }

    @Test
    @DisplayName("linkTenant should set tenant ID")
    void linkTenant_Success() {
        UUID tenantId = UUID.randomUUID();
        when(schoolRepository.findById(schoolId)).thenReturn(Optional.of(sampleSchool));
        when(schoolRepository.save(any(School.class))).thenReturn(sampleSchool);
        when(schoolBranchRepository.countBySchoolId(schoolId)).thenReturn(1L);
        when(schoolBranchRepository.findBySchoolIdAndMainBranchTrue(schoolId)).thenReturn(Optional.of(sampleBranch));

        SchoolResponse response = schoolService.linkTenant(schoolId, tenantId);

        assertThat(response).isNotNull();
        assertThat(sampleSchool.getTenantId()).isEqualTo(tenantId);
    }

    @Test
    @DisplayName("addBranch should add branch to school")
    void addBranch_Success() {
        CreateBranchRequest request = new CreateBranchRequest(
                "North Campus", false, "Sector 45", null, "Gurugram", "Haryana", "122001", "India", "north@dpa.edu.in", "+919876543211");

        when(schoolRepository.findById(schoolId)).thenReturn(Optional.of(sampleSchool));
        when(schoolBranchRepository.findByBranchCode(any())).thenReturn(Optional.empty());
        when(schoolBranchRepository.save(any(SchoolBranch.class))).thenAnswer(inv -> {
            SchoolBranch b = inv.getArgument(0);
            b.setId(UUID.randomUUID());
            return b;
        });

        SchoolBranchResponse response = schoolService.addBranch(schoolId, request);

        assertThat(response).isNotNull();
        assertThat(response.branchName()).isEqualTo("North Campus");
        assertThat(response.isMainBranch()).isFalse();
        assertThat(response.status()).isEqualTo(BranchStatus.ACTIVE);
    }

    @Test
    @DisplayName("updateBranch should update branch details")
    void updateBranch_Success() {
        UpdateBranchRequest request = new UpdateBranchRequest(
                "Updated Campus Name", true, "New Address", null, "Dwarka", "Delhi", "110075", "India", "dwarka2@dpa.edu.in", "+919876543219", BranchStatus.ACTIVE);

        when(schoolRepository.findById(schoolId)).thenReturn(Optional.of(sampleSchool));
        when(schoolBranchRepository.findById(branchId)).thenReturn(Optional.of(sampleBranch));
        when(schoolBranchRepository.save(any(SchoolBranch.class))).thenReturn(sampleBranch);

        SchoolBranchResponse response = schoolService.updateBranch(schoolId, branchId, request);

        assertThat(response).isNotNull();
        assertThat(sampleBranch.getBranchName()).isEqualTo("Updated Campus Name");
    }
}
