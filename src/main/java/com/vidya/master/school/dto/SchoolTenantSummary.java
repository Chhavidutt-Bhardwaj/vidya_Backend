package com.vidya.master.school.dto;

import com.vidya.master.tenant.entity.TenantStatus;

import java.time.Instant;

/**
 * The school's tenant as shown to platform administrators: code and status only. Connection details
 * (host, database name, credential references) are deliberately not included.
 */
public record SchoolTenantSummary(String tenantCode, TenantStatus status, Instant provisionedAt, Instant suspendedAt) {
}
