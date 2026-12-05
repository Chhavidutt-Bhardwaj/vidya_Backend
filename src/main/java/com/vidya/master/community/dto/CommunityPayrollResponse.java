package com.vidya.master.community.dto;

import com.vidya.master.community.entity.PayrollFrequency;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

/**
 * A payroll configuration of a community.
 */
public record CommunityPayrollResponse(
        UUID id,
        UUID communityId,
        PayrollFrequency payrollFrequency,
        Integer payrollDay,
        Integer payrollCycleStartDay,
        Integer payrollCycleEndDay,
        Map<String, Object> baseSalaryStructure,
        Map<String, Object> deductionConfig,
        Map<String, Object> allowanceConfig,
        Map<String, Object> taxConfig,
        Boolean isActive,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        Instant createdAt,
        Instant updatedAt,
        UUID createdBy,
        UUID updatedBy
) {}
