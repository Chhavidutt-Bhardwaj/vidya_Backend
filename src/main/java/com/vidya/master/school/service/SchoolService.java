package com.vidya.master.school.service;

import com.vidya.master.school.dto.CreateBranchRequest;
import com.vidya.master.school.dto.CreateSchoolRequest;
import com.vidya.master.school.dto.MasterStatsResponse;
import com.vidya.master.school.dto.SchoolBranchResponse;
import com.vidya.master.school.dto.SchoolResponse;
import com.vidya.master.school.dto.UpdateBranchRequest;
import com.vidya.master.school.dto.UpdateSchoolRequest;
import com.vidya.master.school.entity.SchoolBoard;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.school.security.SchoolAccess;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PostAuthorize;
import org.springframework.security.access.prepost.PreAuthorize;

import java.util.UUID;

/**
 * Service interface for School and Branch management operations.
 *
 * <p><b>Authorization is enforced here</b> (method security on every method, rules in
 * {@link SchoolAccess}), so no caller can bypass it. Per-school methods take the school id first.
 */
public interface SchoolService {

    @PreAuthorize(SchoolAccess.CREATE)
    SchoolResponse createSchool(CreateSchoolRequest request);

    @PreAuthorize(SchoolAccess.READ_ONE)
    SchoolResponse getSchoolById(UUID id);

    @PreAuthorize(SchoolAccess.LOOKUP)
    @PostAuthorize(SchoolAccess.LOOKUP_RESULT)
    SchoolResponse getSchoolByCode(String code);

    @PreAuthorize(SchoolAccess.LOOKUP)
    @PostAuthorize(SchoolAccess.LOOKUP_RESULT)
    SchoolResponse getSchoolByTenantId(UUID tenantId);

    @PreAuthorize(SchoolAccess.READ_ALL)
    Page<SchoolResponse> getAllSchools(Pageable pageable, SchoolStatus status, SchoolBoard board, String search);

    @PreAuthorize(SchoolAccess.UPDATE_ONE)
    SchoolResponse updateSchool(UUID id, UpdateSchoolRequest request);

    /** Same as {@link #changeSchoolStatus(UUID, SchoolStatus, String)} without a reason. */
    @PreAuthorize(SchoolAccess.CHANGE_STATUS)
    SchoolResponse changeSchoolStatus(UUID id, SchoolStatus newStatus);

    /**
     * Changes a school's status following {@link SchoolStatusPolicy} and applies the matching tenant
     * status in the same transaction (suspension really blocks school users). Audited.
     *
     * @throws com.vidya.common.exception.InvalidStateTransitionException for a change the policy refuses
     */
    @PreAuthorize(SchoolAccess.CHANGE_STATUS)
    SchoolResponse changeSchoolStatus(UUID id, SchoolStatus newStatus, String reason);

    /** Number of schools per status (one aggregate query). */
    @PreAuthorize(SchoolAccess.READ_ALL)
    java.util.Map<SchoolStatus, Long> countSchoolsByStatus();

    /** The school's tenant (code and status only), if one has been created. */
    @PreAuthorize(SchoolAccess.READ_ALL)
    java.util.Optional<com.vidya.master.school.dto.SchoolTenantSummary> findTenantSummary(UUID schoolId);

    @PreAuthorize(SchoolAccess.UPDATE_ANY)
    SchoolResponse linkTenant(UUID schoolId, UUID tenantId);

    @PreAuthorize(SchoolAccess.UPDATE_ONE)
    SchoolBranchResponse addBranch(UUID schoolId, CreateBranchRequest request);

    @PreAuthorize(SchoolAccess.UPDATE_ONE)
    SchoolBranchResponse updateBranch(UUID schoolId, UUID branchId, UpdateBranchRequest request);

    @PreAuthorize(SchoolAccess.READ_ONE)
    Page<SchoolBranchResponse> getSchoolBranches(UUID schoolId, Pageable pageable);

    @PreAuthorize(SchoolAccess.READ_ONE)
    SchoolBranchResponse getBranchById(UUID schoolId, UUID branchId);

    /**
     * The school's branch with this code (one indexed query scoped to the school), or empty when the
     * school has no branch with that code. A branch of another school is never returned.
     */
    @PreAuthorize(SchoolAccess.READ_ONE)
    java.util.Optional<SchoolBranchResponse> findBranchByCode(UUID schoolId, String branchCode);

    @PreAuthorize(SchoolAccess.READ_ALL)
    MasterStatsResponse getMasterStats();
}
