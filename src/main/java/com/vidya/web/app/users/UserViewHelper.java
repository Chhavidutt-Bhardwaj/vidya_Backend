package com.vidya.web.app.users;

import com.vidya.security.access.AccessScope;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.session.entity.LoginEventType;
import com.vidya.security.session.entity.SessionStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Formatting helpers for the user pages, exposed to templates as {@code ${uv}}. Pure functions; no data access.
 */
@Component
public class UserViewHelper {

    /** Lock durations offered by the lock dialog (key = form value). */
    public static final Map<String, Duration> LOCK_DURATIONS;

    static {
        Map<String, Duration> d = new LinkedHashMap<>();
        d.put("PT1H", Duration.ofHours(1));
        d.put("PT24H", Duration.ofHours(24));
        d.put("P7D", Duration.ofDays(7));
        d.put("P30D", Duration.ofDays(30));
        LOCK_DURATIONS = java.util.Collections.unmodifiableMap(d);
    }

    public Map<String, String> lockDurations() {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("PT1H", "1 hour");
        labels.put("PT24H", "24 hours");
        labels.put("P7D", "7 days");
        labels.put("P30D", "30 days");
        return labels;
    }

    public String accountType(PlatformRole role) {
        if (role == null) {
            return "—";
        }
        return switch (role) {
            case PLATFORM_SUPER_ADMIN -> "Super Admin";
            case PLATFORM_ADMIN -> "Platform Admin";
            case PLATFORM_STAFF -> "Platform Staff";
            case COMMUNITY_ADMIN -> "Community Admin";
            case COMMUNITY_ROLE_MANAGER -> "Community Role Manager";
            case COMMUNITY_MANAGER -> "Community Manager";
            case FIELD_AGENT -> "Field Agent";
            default -> role.name();
        };
    }

    public String scope(AccessScope scope) {
        if (scope == null) {
            return "—";
        }
        return switch (scope) {
            case PLATFORM -> "Platform";
            case COMMUNITY -> "Community";
            case SCHOOL -> "School";
            case SCHOOL_PORTAL -> "School portal";
        };
    }

    public String status(UserStatus status) {
        if (status == null) {
            return "—";
        }
        return switch (status) {
            case ACTIVE -> "Active";
            case INACTIVE -> "Inactive";
            case SUSPENDED -> "Suspended";
            case DELETED -> "Deleted";
        };
    }

    public String tone(Object value) {
        if (value instanceof UserStatus s) {
            return switch (s) {
                case ACTIVE -> "success";
                case INACTIVE -> "neutral";
                case SUSPENDED -> "warning";
                case DELETED -> "danger";
            };
        }
        if (value instanceof SessionStatus s) {
            return s == SessionStatus.ACTIVE ? "success" : "neutral";
        }
        if (value instanceof LoginEventType e) {
            return switch (e) {
                case LOGIN_SUCCESS, TOKEN_REFRESHED -> "success";
                case LOGIN_FAILED, SESSION_REVOKED -> "warning";
                case ACCOUNT_LOCKED, TOKEN_REUSE_DETECTED -> "danger";
                case LOGOUT, LOGOUT_ALL -> "neutral";
            };
        }
        return "neutral";
    }

    public String event(LoginEventType e) {
        if (e == null) {
            return "—";
        }
        return switch (e) {
            case LOGIN_SUCCESS -> "Signed in";
            case LOGIN_FAILED -> "Sign-in failed";
            case ACCOUNT_LOCKED -> "Locked after failed attempts";
            case LOGOUT -> "Signed out";
            case LOGOUT_ALL -> "Signed out everywhere";
            case TOKEN_REFRESHED -> "Session refreshed";
            case SESSION_REVOKED -> "Session revoked";
            case TOKEN_REUSE_DETECTED -> "Token reuse detected";
        };
    }

    /** Readable reason a session ended or a sign-in failed (known codes only; others shown as is). */
    public String reason(String code) {
        if (code == null || code.isBlank()) {
            return "—";
        }
        return switch (code) {
            case "REVOKED_BY_ADMIN" -> "Revoked by an administrator";
            case "REVOKED_BY_USER" -> "Revoked by the user";
            case "LOGOUT" -> "Signed out";
            case "LOGOUT_ALL" -> "Signed out everywhere";
            case "SESSION_LIMIT" -> "Session limit reached";
            case "EXPIRED" -> "Expired";
            case "REFRESH_TOKEN_REUSE" -> "Token reuse detected";
            case "ACCOUNT_INACTIVE" -> "Account not active";
            case "ACCOUNT_LOCKED" -> "Account locked";
            case "BAD_CREDENTIALS", "INVALID_CREDENTIALS" -> "Wrong password";
            case "MAX_FAILED_ATTEMPTS" -> "Too many failed attempts";
            default -> code.startsWith("ACCOUNT_") ? "Account " + code.substring(8).toLowerCase() : code;
        };
    }

    public String auditAction(String action) {
        if (action == null) {
            return "—";
        }
        return switch (action) {
            case "CREATE" -> "Account created";
            case "UPDATE" -> "Account updated";
            case "STATUS_CHANGE" -> "Status or lock changed";
            case "DELETE" -> "Account deleted";
            case "LOGIN" -> "Sign-in";
            case "LOGOUT" -> "Sign-out";
            case "ACCESS_DENIED" -> "Access denied";
            default -> action;
        };
    }

    public String auditKey(String key) {
        if (key == null) {
            return "";
        }
        boolean before = key.startsWith("Before: ");
        String k = before ? key.substring(8) : key;
        String label = switch (k) {
            case "status" -> "Status";
            case "accountType" -> "Account type";
            case "userCode" -> "User code";
            case "locked" -> "Locked";
            case "lockedUntil" -> "Locked until";
            case "reason" -> "Reason";
            case "roleAssigned" -> "Role assigned";
            case "roleRevoked" -> "Role revoked";
            case "sessionsEnded" -> "Sessions ended";
            case "sessionRevoked" -> "Session revoked";
            case "fields" -> "Fields changed";
            case "emailChanged" -> "E-mail changed";
            default -> k;
        };
        return before ? "Previous " + label.toLowerCase() : label;
    }
}
