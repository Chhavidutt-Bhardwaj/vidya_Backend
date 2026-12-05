package com.vidya.master.community.dto;

import com.vidya.master.community.entity.CommissionBasis;
import com.vidya.master.community.entity.CommissionType;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

/**
 * A commission configuration of a community.
 */
public record CommunityCommissionResponse(
        UUID id,
        UUID communityId,
        CommissionType commissionType,
        BigDecimal commissionRate,
        CommissionBasis commissionBasis,
        Map<String, Object> tierConfig,
        BigDecimal minimumThreshold,
        BigDecimal maximumCap,
        String paymentTerms,
        Boolean isActive,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        Instant createdAt,
        Instant updatedAt,
        UUID createdBy,
        UUID updatedBy
) {}
