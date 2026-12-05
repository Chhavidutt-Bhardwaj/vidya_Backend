package com.vidya.web.app.access;

import com.vidya.security.access.AccessScope;
import com.vidya.security.access.entity.AccessPermission;
import com.vidya.security.access.entity.UserPermissionOverride;
import com.vidya.security.access.service.AccessExplanation;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;

/**
 * Display labels of the Access Management pages (exposed to templates as {@code av}). Module names are
 * display groupings of the module codes stored in the database; nothing here decides access.
 */
@Component
public class AccessViewHelper {

    private static final java.time.ZoneId ZONE = java.time.ZoneId.of("Asia/Kolkata");
    private static final java.time.format.DateTimeFormatter DATE_TIME =
            java.time.format.DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm", Locale.ENGLISH);

    private static final Map<String, String> MODULES = Map.ofEntries(
            Map.entry("ACCESS_CONTROL", "Access management"),
            Map.entry("USERS", "Platform users"),
            Map.entry("SESSION", "Sessions"),
            Map.entry("SCHOOL", "School management"),
            Map.entry("ONBOARDING", "School onboarding"),
            Map.entry("SUBSCRIPTION", "Subscriptions"),
            Map.entry("PAYMENT", "Payments"),
            Map.entry("COMMUNITY", "Community"),
            Map.entry("DASHBOARD", "Dashboard"),
            Map.entry("AUDIT", "Audit logs"),
            Map.entry("TENANT", "Tenants"),
            Map.entry("SCHOOL_ACCESS_CONTROL", "School access control"),
            Map.entry("ACADEMICS", "Academics"),
            Map.entry("ATTENDANCE", "Attendance"),
            Map.entry("CALENDAR", "Calendar"),
            Map.entry("EXAMINATION", "Examinations"),
            Map.entry("STAFF", "Staff"),
            Map.entry("STUDENTS", "Students"),
            Map.entry("SUBJECTS", "Subjects"),
            Map.entry("TIMETABLE", "Timetable"),
            Map.entry("FEES", "Fees"),
            Map.entry("GENERAL", "General"));

    private static final Map<String, String> AUDIT_KEYS = Map.ofEntries(
            Map.entry("code", "Code"), Map.entry("name", "Name"), Map.entry("description", "Description"),
            Map.entry("scope", "Scope"), Map.entry("active", "Active"), Map.entry("module", "Module"),
            Map.entry("permissionsAdded", "Permissions added"), Map.entry("permissionsRemoved", "Permissions removed"),
            Map.entry("roleAssigned", "Role assigned"), Map.entry("roleRevoked", "Role revoked"),
            Map.entry("overrideSet", "Override"), Map.entry("overrideRemoved", "Override removed"),
            Map.entry("effect", "Effect"), Map.entry("validUntil", "Valid until"), Map.entry("reason", "Reason"),
            Map.entry("notes", "Notes"), Map.entry("fields", "Fields"));

    public String module(String code) {
        if (code == null) {
            return "General";
        }
        String known = MODULES.get(code);
        if (known != null) {
            return known;
        }
        String words = code.replace('_', ' ').toLowerCase(Locale.ROOT);
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    public String scope(Object scope) {
        if (scope instanceof AccessScope s) {
            return switch (s) {
                case PLATFORM -> "Platform";
                case COMMUNITY -> "Community";
                case SCHOOL -> "School";
                case SCHOOL_PORTAL -> "School portal";
            };
        }
        if (scope instanceof AccessPermission.PermissionScope s) {
            return switch (s) {
                case PLATFORM -> "Platform";
                case COMMUNITY -> "Community";
                case SCHOOL -> "School";
            };
        }
        return scope == null ? "" : scope.toString();
    }

    public String effect(UserPermissionOverride.Effect effect) {
        return effect == UserPermissionOverride.Effect.DENY ? "Deny" : "Grant";
    }

    public String effectTone(UserPermissionOverride.Effect effect) {
        return effect == UserPermissionOverride.Effect.DENY ? "danger" : "success";
    }

    public String outcome(AccessExplanation.Outcome o) {
        return switch (o) {
            case ALLOWED -> "Allowed";
            case DENIED -> "Denied by override";
            case REMOVED_SCOPE -> "Not available to this account type";
            case REMOVED_FEATURE -> "Not in the school's plan";
            case INACTIVE -> "Permission inactive";
        };
    }

    public String outcomeTone(AccessExplanation.Outcome o) {
        return switch (o) {
            case ALLOWED -> "success";
            case DENIED -> "danger";
            default -> "warning";
        };
    }

    public String via(AccessExplanation.RoleVia via) {
        return via == AccessExplanation.RoleVia.ACCOUNT_TYPE ? "Account type" : "Assigned role";
    }

    public String auditAction(String action) {
        if (action == null) {
            return "Changed";
        }
        return switch (action) {
            case "CREATE" -> "Created";
            case "UPDATE" -> "Changed";
            case "DELETE" -> "Deleted";
            case "STATUS_CHANGE" -> "Status changed";
            default -> action;
        };
    }

    public String auditKey(String key) {
        if (key == null) {
            return "";
        }
        if (key.startsWith("Before: ")) {
            return "Before: " + AUDIT_KEYS.getOrDefault(key.substring(8), key.substring(8));
        }
        return AUDIT_KEYS.getOrDefault(key, key);
    }

    /** An audit detail value for display: stored instants (e.g. "Valid until") are shown in India time like the rest of the UI. */
    public String auditValue(String key, String value) {
        if (value != null && key != null && key.endsWith("validUntil")) {
            try {
                return DATE_TIME.format(java.time.Instant.parse(value).atZone(ZONE)) + " IST";
            } catch (java.time.format.DateTimeParseException notAnInstant) {
                return value;
            }
        }
        return value;
    }

    public String activityKind(String kind) {
        return switch (kind) {
            case "ROLE" -> "Role";
            case "PERMISSION" -> "Permission";
            default -> "Account";
        };
    }
}
