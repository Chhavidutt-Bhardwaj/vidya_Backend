package com.vidya.master.community.dto;

import com.vidya.master.community.entity.LoginStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * A login event of a community member. The session id is deliberately not exposed.
 */
public record CommunityLoginHistoryResponse(
        UUID id,
        UUID communityId,
        UUID platformUserId,
        Instant loginTime,
        Instant logoutTime,
        String ipAddress,
        String userAgent,
        String deviceType,
        String browser,
        String location,
        LoginStatus loginStatus,
        String failureReason
) {}
