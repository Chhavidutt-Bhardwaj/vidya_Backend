package com.vidya.master.audit.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vidya.common.correlation.MdcKeys;
import com.vidya.master.audit.entity.AuditLog;
import com.vidya.master.audit.repository.AuditLogRepository;
import com.vidya.security.user.PlatformUserDetails;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Records administrative changes (who changed what, when, from where) in {@code audit_log}.
 *
 * <ul>
 *   <li><b>Actor:</b> always the signed-in principal from the security context, never a value from the
 *       request. Without a signed-in user (startup, background jobs) the actor is {@code SYSTEM}.</li>
 *   <li><b>Same transaction</b> as the change ({@link Propagation#MANDATORY}): the audit row is written
 *       only if the change commits, and a change cannot commit without its audit row.</li>
 *   <li><b>Content:</b> the caller passes a small map of non-sensitive values (codes, statuses, a
 *       reason). Serialized with Jackson, never by string concatenation. Never pass passwords, tokens,
 *       session ids or request bodies.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class AdminAuditService {

    /** Values allowed by {@code chk_audit_action}. */
    public enum Action { CREATE, UPDATE, DELETE, STATUS_CHANGE }

    private static final int MAX_TEXT = 500;

    private final AuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;

    @Transactional(transactionManager = "masterTransactionManager", propagation = Propagation.MANDATORY)
    public void record(String entityType, UUID entityId, Action action,
                       Map<String, ?> before, Map<String, ?> after) {
        UUID actor = currentActor();
        AuditLog entry = new AuditLog(entityType, entityId, action.name(), json(before), json(after),
                actor, actor == null ? "SYSTEM" : "PLATFORM_USER", MDC.get(MdcKeys.CORRELATION_ID), clientIp());
        auditLogRepository.save(entry);
    }

    /**
     * Whether this entity already has an entry whose new values contain all of {@code values} (for example a
     * provider event already recorded). Used to keep repeated deliveries of one event to a single entry.
     */
    @Transactional(transactionManager = "masterTransactionManager", propagation = Propagation.MANDATORY)
    public boolean hasEntry(String entityType, UUID entityId, Map<String, ?> values) {
        String json = json(values);
        return json != null && auditLogRepository.existsEntryWithValues(entityType, entityId, json);
    }

    /** Builds an ordered map, skipping null values and trimming long text. */
    public static Map<String, Object> values(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            Object value = keyValues[i + 1];
            if (value == null) {
                continue;
            }
            if (value instanceof Enum<?> e) {
                value = e.name();
            } else if (value instanceof String s && s.length() > MAX_TEXT) {
                value = s.substring(0, MAX_TEXT);
            }
            map.put(String.valueOf(keyValues[i]), value);
        }
        return map;
    }

    private String json(Map<String, ?> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(values);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Audit values could not be serialized", e);
        }
    }

    private static UUID currentActor() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof PlatformUserDetails user) {
            return user.getUserId();
        }
        return null;
    }

    private static String clientIp() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            HttpServletRequest request = attrs.getRequest();
            String ip = request.getRemoteAddr();
            return ip == null || ip.length() <= 50 ? ip : ip.substring(0, 50);
        }
        return null;
    }
}
