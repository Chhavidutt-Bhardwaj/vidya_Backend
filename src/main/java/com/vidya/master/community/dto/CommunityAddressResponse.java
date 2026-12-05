package com.vidya.master.community.dto;

import com.vidya.master.community.entity.AddressType;

import java.time.Instant;
import java.util.UUID;

/**
 * An address of a community.
 */
public record CommunityAddressResponse(
        UUID id,
        UUID communityId,
        AddressType addressType,
        String addressLine1,
        String addressLine2,
        String landmark,
        String city,
        String state,
        String pincode,
        String country,
        Boolean isPrimary,
        Instant createdAt,
        Instant updatedAt,
        UUID createdBy,
        UUID updatedBy
) {}
