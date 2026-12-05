package com.vidya.master.community.service;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.master.community.dto.CommissionLedgerResponse;
import com.vidya.master.community.dto.CommunityAddressResponse;
import com.vidya.master.community.dto.CommunityBankAccountResponse;
import com.vidya.master.community.dto.CommunityCommissionResponse;
import com.vidya.master.community.dto.CommunityLoginHistoryResponse;
import com.vidya.master.community.dto.CommunityPayrollResponse;
import com.vidya.master.community.dto.CommunityPersonalDetailRequest;
import com.vidya.master.community.dto.CommunityPersonalDetailResponse;
import com.vidya.master.community.dto.CommunityProfessionalDetailResponse;
import com.vidya.master.community.entity.CommissionType;
import com.vidya.master.community.entity.Community;
import com.vidya.master.community.entity.CommunityAddress;
import com.vidya.master.community.entity.CommunityBankDetail;
import com.vidya.master.community.entity.CommunityCommission;
import com.vidya.master.community.entity.CommunityCommissionLedgerEntry;
import com.vidya.master.community.entity.CommunityLoginHistory;
import com.vidya.master.community.entity.CommunityPayroll;
import com.vidya.master.community.entity.CommunityPersonalDetail;
import com.vidya.master.community.entity.CommunityProfessionalDetail;
import com.vidya.master.community.entity.LoginStatus;
import com.vidya.master.community.repository.*;
import com.vidya.master.community.security.CommunityAccess;
import com.vidya.master.community.security.SensitiveDataMasking;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Service for managing community detail tables (personal, professional, address, bank, payroll, commission, login history).
 *
 * <p><b>Authorization</b> is enforced here, not in the controller: every method reachable from the API carries
 * a {@link CommunityAccess} rule, and the community id is always the first argument. Results are DTOs, never
 * entities. PAN, Aadhaar and bank account numbers are always masked ({@link SensitiveDataMasking}) and are
 * never logged or put into exception messages.
 *
 * <p>{@link #recordLogin}, {@link #recordLogout} and {@link #recordOnboardingCommission} are internal
 * operations for server-side callers only. They are not exposed over HTTP and carry no rule.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CommunityDetailService {

    private static final String MASTER_TX = "masterTransactionManager";

    private final CommunityRepository communityRepository;
    private final CommunityPersonalDetailRepository personalDetailRepository;
    private final CommunityProfessionalDetailRepository professionalDetailRepository;
    private final CommunityAddressRepository addressRepository;
    private final CommunityBankDetailRepository bankDetailRepository;
    private final CommunityPayrollRepository payrollRepository;
    private final CommunityCommissionRepository commissionRepository;
    private final CommunityLoginHistoryRepository loginHistoryRepository;
    private final CommunityCommissionLedgerRepository commissionLedgerRepository;

    // ==================== Personal Details ====================

    @PreAuthorize(CommunityAccess.PERSONAL_EDIT)
    @Transactional(transactionManager = MASTER_TX)
    public CommunityPersonalDetailResponse createPersonalDetail(UUID communityId, CommunityPersonalDetailRequest request) {
        rejectSensitiveIdentityChange(request);
        Community community = communityRepository.findById(communityId)
                .orElseThrow(() -> new ResourceNotFoundException("Community", communityId));

        if (personalDetailRepository.existsByCommunityId(communityId)) {
            throw new BusinessException("Personal details already exist for this community");
        }

        CommunityPersonalDetail detail = new CommunityPersonalDetail(
                community,
                request.getContactPersonName(),
                request.getDesignation(),
                request.getAlternateEmail(),
                request.getAlternatePhone(),
                request.getDateOfBirth(),
                request.getGender(),
                null,
                null
        );

        CommunityPersonalDetail saved = personalDetailRepository.save(detail);
        log.info("Created personal details for community: {}", communityId);

        return mapToPersonalDetailResponse(saved);
    }

    /** Updates the profile fields. PAN and Aadhaar are left unchanged. */
    @PreAuthorize(CommunityAccess.PERSONAL_EDIT)
    @Transactional(transactionManager = MASTER_TX)
    public CommunityPersonalDetailResponse updatePersonalDetail(UUID communityId, CommunityPersonalDetailRequest request) {
        rejectSensitiveIdentityChange(request);
        CommunityPersonalDetail detail = personalDetailRepository.findByCommunityId(communityId)
                .orElseThrow(() -> new ResourceNotFoundException("CommunityPersonalDetail", communityId));

        detail.setContactPersonName(request.getContactPersonName());
        detail.setDesignation(request.getDesignation());
        detail.setAlternateEmail(request.getAlternateEmail());
        detail.setAlternatePhone(request.getAlternatePhone());
        detail.setDateOfBirth(request.getDateOfBirth());
        detail.setGender(request.getGender());

        CommunityPersonalDetail saved = personalDetailRepository.save(detail);
        log.info("Updated personal details for community: {}", communityId);

        return mapToPersonalDetailResponse(saved);
    }

    @PreAuthorize(CommunityAccess.PERSONAL_READ)
    @Transactional(transactionManager = MASTER_TX, readOnly = true)
    public CommunityPersonalDetailResponse getPersonalDetail(UUID communityId) {
        CommunityPersonalDetail detail = personalDetailRepository.findByCommunityId(communityId)
                .orElseThrow(() -> new ResourceNotFoundException("CommunityPersonalDetail", communityId));
        return mapToPersonalDetailResponse(detail);
    }

    // ==================== Professional Details ====================

    @PreAuthorize(CommunityAccess.PROFESSIONAL_EDIT)
    @Transactional(transactionManager = MASTER_TX)
    public CommunityProfessionalDetailResponse createProfessionalDetail(UUID communityId, Map<String, Object> request) {
        Community community = communityRepository.findById(communityId)
                .orElseThrow(() -> new ResourceNotFoundException("Community", communityId));

        if (professionalDetailRepository.existsByCommunityId(communityId)) {
            throw new BusinessException("Professional details already exist for this community");
        }

        CommunityProfessionalDetail detail = new CommunityProfessionalDetail(
                community,
                (String) request.get("organizationType"),
                (String) request.get("industry"),
                (String) request.get("businessRegistrationNumber"),
                (String) request.get("gstNumber"),
                (String) request.get("companyWebsite"),
                (String) request.get("linkedinProfile"),
                (Integer) request.get("yearsInOperation"),
                (Integer) request.get("employeeCount"),
                com.vidya.master.community.entity.AnnualRevenueRange.valueOf((String) request.get("annualRevenueRange"))
        );

        CommunityProfessionalDetail saved = professionalDetailRepository.save(detail);
        log.info("Created professional details for community: {}", communityId);

        return mapToProfessionalDetailResponse(saved);
    }

    @PreAuthorize(CommunityAccess.PROFESSIONAL_READ)
    @Transactional(transactionManager = MASTER_TX, readOnly = true)
    public CommunityProfessionalDetailResponse getProfessionalDetail(UUID communityId) {
        return professionalDetailRepository.findByCommunityId(communityId)
                .map(CommunityDetailService::mapToProfessionalDetailResponse)
                .orElseThrow(() -> new ResourceNotFoundException("CommunityProfessionalDetail", communityId));
    }

    // ==================== Address Management ====================

    @PreAuthorize(CommunityAccess.ADDRESS_EDIT)
    @Transactional(transactionManager = MASTER_TX)
    public CommunityAddressResponse addAddress(UUID communityId, Map<String, Object> request) {
        Community community = communityRepository.findById(communityId)
                .orElseThrow(() -> new ResourceNotFoundException("Community", communityId));

        CommunityAddress address = new CommunityAddress(
                community,
                com.vidya.master.community.entity.AddressType.valueOf((String) request.get("addressType")),
                (String) request.get("addressLine1"),
                (String) request.get("addressLine2"),
                (String) request.get("landmark"),
                (String) request.get("city"),
                (String) request.get("state"),
                (String) request.get("pincode"),
                (String) request.get("country"),
                (Boolean) request.get("isPrimary")
        );

        CommunityAddress saved = addressRepository.save(address);
        log.info("Added address for community: {}", communityId);

        return mapToAddressResponse(saved);
    }

    @PreAuthorize(CommunityAccess.ADDRESS_READ)
    @Transactional(transactionManager = MASTER_TX, readOnly = true)
    public List<CommunityAddressResponse> getAddresses(UUID communityId) {
        return addressRepository.findByCommunityId(communityId).stream()
                .map(CommunityDetailService::mapToAddressResponse)
                .toList();
    }

    // ==================== Bank Details ====================

    /**
     * Adds a bank account. Only the first account may be primary: switching the primary (payout) account
     * would need the approval workflow, which the backend does not have.
     */
    @PreAuthorize(CommunityAccess.BANK_EDIT)
    @Transactional(transactionManager = MASTER_TX)
    public CommunityBankAccountResponse addBankDetail(UUID communityId, Map<String, Object> request) {
        Community community = communityRepository.findById(communityId)
                .orElseThrow(() -> new ResourceNotFoundException("Community", communityId));

        boolean primary = Boolean.TRUE.equals(request.get("isPrimary"));
        if (primary && bankDetailRepository.findByCommunityIdAndIsPrimaryTrue(communityId).isPresent()) {
            throw new BusinessException("This community already has a primary bank account");
        }

        CommunityBankDetail bankDetail = new CommunityBankDetail(
                community,
                (String) request.get("bankName"),
                (String) request.get("accountNumber"),
                com.vidya.master.community.entity.BankAccountType.valueOf((String) request.get("accountType")),
                (String) request.get("ifscCode"),
                (String) request.get("branchName"),
                (String) request.get("accountHolderName"),
                primary
        );

        CommunityBankDetail saved = bankDetailRepository.save(bankDetail);
        log.info("Added bank detail for community: {}", communityId);

        return mapToBankAccountResponse(saved);
    }

    @PreAuthorize(CommunityAccess.BANK_READ)
    @Transactional(transactionManager = MASTER_TX, readOnly = true)
    public List<CommunityBankAccountResponse> getBankDetails(UUID communityId) {
        return bankDetailRepository.findByCommunityId(communityId).stream()
                .map(CommunityDetailService::mapToBankAccountResponse)
                .toList();
    }

    // ==================== Payroll Management ====================

    @PreAuthorize(CommunityAccess.PAYROLL_EDIT)
    @Transactional(transactionManager = MASTER_TX)
    @SuppressWarnings("unchecked")
    public CommunityPayrollResponse createPayroll(UUID communityId, Map<String, Object> request) {
        Community community = communityRepository.findById(communityId)
                .orElseThrow(() -> new ResourceNotFoundException("Community", communityId));

        CommunityPayroll payroll = new CommunityPayroll(
                community,
                com.vidya.master.community.entity.PayrollFrequency.valueOf((String) request.get("payrollFrequency")),
                (Integer) request.get("payrollDay"),
                (Integer) request.get("payrollCycleStartDay"),
                (Integer) request.get("payrollCycleEndDay"),
                (Map<String, Object>) request.get("baseSalaryStructure"),
                (Map<String, Object>) request.get("deductionConfig"),
                (Map<String, Object>) request.get("allowanceConfig"),
                (Map<String, Object>) request.get("taxConfig"),
                LocalDate.parse((String) request.get("effectiveFrom")),
                request.get("effectiveTo") != null ? LocalDate.parse((String) request.get("effectiveTo")) : null
        );

        CommunityPayroll saved = payrollRepository.save(payroll);
        log.info("Created payroll for community: {}", communityId);

        return mapToPayrollResponse(saved);
    }

    @PreAuthorize(CommunityAccess.PAYROLL_READ)
    @Transactional(transactionManager = MASTER_TX, readOnly = true)
    public List<CommunityPayrollResponse> getPayrolls(UUID communityId) {
        return payrollRepository.findByCommunityId(communityId).stream()
                .map(CommunityDetailService::mapToPayrollResponse)
                .toList();
    }

    // ==================== Commission Management ====================

    @PreAuthorize(CommunityAccess.COMMISSION_EDIT)
    @Transactional(transactionManager = MASTER_TX)
    @SuppressWarnings("unchecked")
    public CommunityCommissionResponse createCommission(UUID communityId, Map<String, Object> request) {
        Community community = communityRepository.findById(communityId)
                .orElseThrow(() -> new ResourceNotFoundException("Community", communityId));

        CommunityCommission commission = new CommunityCommission(
                community,
                com.vidya.master.community.entity.CommissionType.valueOf((String) request.get("commissionType")),
                new BigDecimal(request.get("commissionRate").toString()),
                com.vidya.master.community.entity.CommissionBasis.valueOf((String) request.get("commissionBasis")),
                (Map<String, Object>) request.get("tierConfig"),
                request.get("minimumThreshold") != null ? new BigDecimal(request.get("minimumThreshold").toString()) : null,
                request.get("maximumCap") != null ? new BigDecimal(request.get("maximumCap").toString()) : null,
                (String) request.get("paymentTerms"),
                LocalDate.parse((String) request.get("effectiveFrom")),
                request.get("effectiveTo") != null ? LocalDate.parse((String) request.get("effectiveTo")) : null
        );

        CommunityCommission saved = commissionRepository.save(commission);
        log.info("Created commission for community: {}", communityId);

        return mapToCommissionResponse(saved);
    }

    @PreAuthorize(CommunityAccess.COMMISSION_READ)
    @Transactional(transactionManager = MASTER_TX, readOnly = true)
    public List<CommunityCommissionResponse> getCommissions(UUID communityId) {
        return commissionRepository.findByCommunityId(communityId).stream()
                .map(CommunityDetailService::mapToCommissionResponse)
                .toList();
    }

    // ==================== Login History ====================

    /**
     * Internal: records a login. For server-side callers only (no HTTP endpoint, no rule); request data must
     * come from the server, never from the client.
     */
    @Transactional(transactionManager = MASTER_TX)
    public CommunityLoginHistory recordLogin(UUID communityId, UUID platformUserId, Map<String, Object> metadata) {
        Community community = communityRepository.findById(communityId)
                .orElseThrow(() -> new ResourceNotFoundException("Community", communityId));

        CommunityLoginHistory loginHistory = new CommunityLoginHistory(
                community,
                platformUserId,
                Instant.now(),
                null,
                (String) metadata.get("ipAddress"),
                (String) metadata.get("userAgent"),
                (String) metadata.get("deviceType"),
                (String) metadata.get("browser"),
                (String) metadata.get("location"),
                LoginStatus.SUCCESS,
                null,
                (String) metadata.get("sessionId")
        );

        CommunityLoginHistory saved = loginHistoryRepository.save(loginHistory);
        log.info("Recorded login for user: {} in community: {}", platformUserId, communityId);

        return saved;
    }

    /** Internal: closes the open login of this session in this community. For server-side callers only. */
    @Transactional(transactionManager = MASTER_TX)
    public void recordLogout(UUID communityId, UUID platformUserId, String sessionId) {
        List<CommunityLoginHistory> recentLogins = loginHistoryRepository
                .findByPlatformUserIdOrderByLoginTimeDesc(platformUserId);

        recentLogins.stream()
                .filter(login -> login.getCommunity() != null && communityId.equals(login.getCommunity().getId()))
                .filter(login -> login.getSessionId() != null && login.getSessionId().equals(sessionId))
                .filter(login -> login.getLogoutTime() == null)
                .findFirst()
                .ifPresent(login -> {
                    login.setLogoutTime(Instant.now());
                    loginHistoryRepository.save(login);
                    log.info("Recorded logout for user: {} in community: {}", platformUserId, communityId);
                });
    }

    @PreAuthorize(CommunityAccess.LOGIN_HISTORY_READ)
    @Transactional(transactionManager = MASTER_TX, readOnly = true)
    public List<CommunityLoginHistoryResponse> getLoginHistory(UUID communityId) {
        return loginHistoryRepository.findByCommunityIdOrderByLoginTimeDesc(communityId).stream()
                .map(CommunityDetailService::mapToLoginHistoryResponse)
                .toList();
    }

    // ==================== Commission Ledger ====================

    @PreAuthorize(CommunityAccess.COMMISSION_READ)
    @Transactional(transactionManager = MASTER_TX, readOnly = true)
    public Page<CommissionLedgerResponse> getCommissionLedger(UUID communityId, Pageable pageable) {
        return commissionLedgerRepository.findByCommunityId(communityId, pageable)
                .map(l -> new CommissionLedgerResponse(
                        l.getId(),
                        l.getCommunity().getId(),
                        l.getCommunity().getName(),
                        l.getCommissionType(),
                        l.getSchoolId(),
                        l.getSchoolName(),
                        l.getSupportQuery() != null ? l.getSupportQuery().getId() : null,
                        l.getTicketNumber(),
                        l.getAmount(),
                        l.getCurrency(),
                        l.getStatus(),
                        l.getNotes(),
                        l.getEarnedAt(),
                        l.getPaidAt()
                ));
    }

    /** Internal: for server-side callers only (no HTTP endpoint, no rule). */
    @Transactional(transactionManager = MASTER_TX)
    public CommunityCommissionLedgerEntry recordOnboardingCommission(UUID communityId,
                                                                    UUID schoolId,
                                                                    String schoolName,
                                                                    BigDecimal amount,
                                                                    String notes) {
        Community community = communityRepository.findById(communityId)
                .orElseThrow(() -> new ResourceNotFoundException("Community", communityId));

        CommunityCommissionLedgerEntry entry = new CommunityCommissionLedgerEntry(
                community,
                CommissionType.ONBOARDING,
                schoolId,
                schoolName,
                null,
                null,
                amount != null ? amount : BigDecimal.valueOf(5000.00),
                "INR",
                notes != null ? notes : "Onboarding referral bounty for school " + schoolName
        );
        return commissionLedgerRepository.save(entry);
    }

    // ==================== Sensitive data ====================

    /**
     * PAN and Aadhaar are sensitive-data operations. No permission in the catalogue authorizes them, so a
     * request that sets either is refused, whoever sends it. The message never contains the values.
     */
    private static void rejectSensitiveIdentityChange(CommunityPersonalDetailRequest request) {
        if (request.getPanNumber() != null || request.getAadhaarNumber() != null) {
            throw new AccessDeniedException("PAN and Aadhaar can only be changed with sensitive-data authorization");
        }
    }

    // ==================== Mapping ====================

    private static CommunityPersonalDetailResponse mapToPersonalDetailResponse(CommunityPersonalDetail detail) {
        return new CommunityPersonalDetailResponse(
                detail.getId(),
                detail.getCommunity().getId(),
                detail.getContactPersonName(),
                detail.getDesignation(),
                detail.getAlternateEmail(),
                detail.getAlternatePhone(),
                detail.getDateOfBirth(),
                detail.getGender(),
                SensitiveDataMasking.mask(detail.getPanNumber()),
                SensitiveDataMasking.mask(detail.getAadhaarNumber()),
                detail.getCreatedAt(),
                detail.getUpdatedAt(),
                detail.getCreatedBy(),
                detail.getUpdatedBy()
        );
    }

    private static CommunityProfessionalDetailResponse mapToProfessionalDetailResponse(CommunityProfessionalDetail d) {
        return new CommunityProfessionalDetailResponse(
                d.getId(), d.getCommunity().getId(), d.getOrganizationType(), d.getIndustry(),
                d.getBusinessRegistrationNumber(), d.getGstNumber(), d.getCompanyWebsite(), d.getLinkedinProfile(),
                d.getYearsInOperation(), d.getEmployeeCount(), d.getAnnualRevenueRange(),
                d.getCreatedAt(), d.getUpdatedAt(), d.getCreatedBy(), d.getUpdatedBy());
    }

    private static CommunityAddressResponse mapToAddressResponse(CommunityAddress a) {
        return new CommunityAddressResponse(
                a.getId(), a.getCommunity().getId(), a.getAddressType(), a.getAddressLine1(), a.getAddressLine2(),
                a.getLandmark(), a.getCity(), a.getState(), a.getPincode(), a.getCountry(), a.getIsPrimary(),
                a.getCreatedAt(), a.getUpdatedAt(), a.getCreatedBy(), a.getUpdatedBy());
    }

    private static CommunityBankAccountResponse mapToBankAccountResponse(CommunityBankDetail b) {
        return new CommunityBankAccountResponse(
                b.getId(), b.getCommunity().getId(), b.getBankName(), SensitiveDataMasking.mask(b.getAccountNumber()),
                b.getAccountType(), b.getIfscCode(), b.getBranchName(), b.getAccountHolderName(), b.getIsPrimary(),
                b.getCreatedAt(), b.getUpdatedAt(), b.getCreatedBy(), b.getUpdatedBy());
    }

    private static CommunityPayrollResponse mapToPayrollResponse(CommunityPayroll p) {
        return new CommunityPayrollResponse(
                p.getId(), p.getCommunity().getId(), p.getPayrollFrequency(), p.getPayrollDay(),
                p.getPayrollCycleStartDay(), p.getPayrollCycleEndDay(), p.getBaseSalaryStructure(),
                p.getDeductionConfig(), p.getAllowanceConfig(), p.getTaxConfig(), p.getIsActive(),
                p.getEffectiveFrom(), p.getEffectiveTo(),
                p.getCreatedAt(), p.getUpdatedAt(), p.getCreatedBy(), p.getUpdatedBy());
    }

    private static CommunityCommissionResponse mapToCommissionResponse(CommunityCommission c) {
        return new CommunityCommissionResponse(
                c.getId(), c.getCommunity().getId(), c.getCommissionType(), c.getCommissionRate(),
                c.getCommissionBasis(), c.getTierConfig(), c.getMinimumThreshold(), c.getMaximumCap(),
                c.getPaymentTerms(), c.getIsActive(), c.getEffectiveFrom(), c.getEffectiveTo(),
                c.getCreatedAt(), c.getUpdatedAt(), c.getCreatedBy(), c.getUpdatedBy());
    }

    private static CommunityLoginHistoryResponse mapToLoginHistoryResponse(CommunityLoginHistory h) {
        return new CommunityLoginHistoryResponse(
                h.getId(), h.getCommunity().getId(), h.getPlatformUserId(), h.getLoginTime(), h.getLogoutTime(),
                h.getIpAddress(), h.getUserAgent(), h.getDeviceType(), h.getBrowser(), h.getLocation(),
                h.getLoginStatus(), h.getFailureReason());
    }
}
