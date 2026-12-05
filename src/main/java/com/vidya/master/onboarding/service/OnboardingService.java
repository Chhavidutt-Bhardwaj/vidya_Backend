package com.vidya.master.onboarding.service;

import com.vidya.master.onboarding.dto.InitiateOnboardingRequest;
import com.vidya.master.onboarding.dto.OnboardingDetailResponse;
import com.vidya.master.onboarding.dto.OnboardingResponse;
import com.vidya.master.onboarding.dto.RejectOnboardingRequest;
import com.vidya.master.onboarding.dto.SaveStepDataRequest;
import com.vidya.master.onboarding.dto.VerifyOnboardingRequest;
import com.vidya.master.onboarding.entity.OnboardingSource;
import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.onboarding.security.OnboardingAccess;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PostAuthorize;
import org.springframework.security.access.prepost.PreAuthorize;

import java.util.UUID;

/**
 * Service for the multi-step school onboarding wizard state machine.
 *
 * <p>Every method is authorized here ({@link OnboardingAccess}), with the same rules the REST API applies
 * at its controllers, so any caller (REST, web pages, future modules) goes through them.
 */
public interface OnboardingService {

    @PreAuthorize(OnboardingAccess.CREATE)
    OnboardingResponse initiateOnboarding(InitiateOnboardingRequest request);

    @PreAuthorize(OnboardingAccess.ONE_READ)
    OnboardingResponse getOnboardingById(UUID id);

    @PreAuthorize(OnboardingAccess.LOOKUP)
    @PostAuthorize(OnboardingAccess.LOOKUP_RESULT)
    OnboardingResponse getOnboardingByCode(String code);

    @PreAuthorize(OnboardingAccess.ONE_READ)
    OnboardingDetailResponse getOnboardingDetail(UUID id);

    @PreAuthorize(OnboardingAccess.ONE_UPDATE)
    OnboardingResponse saveStepData(UUID id, SaveStepDataRequest request);

    @PreAuthorize(OnboardingAccess.ONE_UPDATE)
    OnboardingResponse submitOnboarding(UUID id);

    @PreAuthorize(OnboardingAccess.ONE_VERIFY)
    OnboardingResponse verifyOnboarding(UUID id, VerifyOnboardingRequest request);

    @PreAuthorize(OnboardingAccess.ONE_APPROVE)
    OnboardingResponse approveOnboarding(UUID id, String notes);

    @PreAuthorize(OnboardingAccess.ONE_APPROVE)
    OnboardingResponse rejectOnboarding(UUID id, RejectOnboardingRequest request);

    @PreAuthorize(OnboardingAccess.LIST)
    Page<OnboardingResponse> getAllOnboardings(Pageable pageable, OnboardingStatus status, OnboardingSource source, UUID communityId);
}
