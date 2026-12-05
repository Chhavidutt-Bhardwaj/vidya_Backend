package com.vidya.master.community.dto;

import com.vidya.master.community.entity.BankAccountType;

import java.time.Instant;
import java.util.UUID;

/**
 * A bank account of a community. {@code accountNumber} is always masked (last four digits visible).
 */
public record CommunityBankAccountResponse(
        UUID id,
        UUID communityId,
        String bankName,
        /** Masked, e.g. {@code ********2333}. */
        String accountNumber,
        BankAccountType accountType,
        String ifscCode,
        String branchName,
        String accountHolderName,
        Boolean isPrimary,
        Instant createdAt,
        Instant updatedAt,
        UUID createdBy,
        UUID updatedBy
) {}
