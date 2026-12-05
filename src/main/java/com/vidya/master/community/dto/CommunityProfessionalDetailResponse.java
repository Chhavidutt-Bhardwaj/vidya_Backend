package com.vidya.master.community.dto;

import com.vidya.master.community.entity.AnnualRevenueRange;

import java.time.Instant;
import java.util.UUID;

/**
 * Professional details of a community. Never the entity: it references the community graph.
 */
public record CommunityProfessionalDetailResponse(
        UUID id,
        UUID communityId,
        String organizationType,
        String industry,
        String businessRegistrationNumber,
        String gstNumber,
        String companyWebsite,
        String linkedinProfile,
        Integer yearsInOperation,
        Integer employeeCount,
        AnnualRevenueRange annualRevenueRange,
        Instant createdAt,
        Instant updatedAt,
        UUID createdBy,
        UUID updatedBy
) {}
