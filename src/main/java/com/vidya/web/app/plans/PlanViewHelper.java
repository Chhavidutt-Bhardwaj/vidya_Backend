package com.vidya.web.app.plans;

import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.PlanStatus;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;

/** Display labels of the Subscription Plans pages (exposed to templates as {@code pv}); nothing here decides anything. */
@Component
public class PlanViewHelper {

    private static final Map<String, String> AUDIT_KEYS = Map.ofEntries(
            Map.entry("code", "Code"), Map.entry("version", "Version"), Map.entry("name", "Name"),
            Map.entry("description", "Description"), Map.entry("status", "Status"),
            Map.entry("billingCycle", "Billing period"), Map.entry("basePrice", "Price"), Map.entry("currency", "Currency"),
            Map.entry("trialDays", "Trial days"), Map.entry("tier", "Tier"), Map.entry("custom", "Custom plan"),
            Map.entry("targetSchool", "School"), Map.entry("effectiveFrom", "Effective from"),
            Map.entry("effectiveTo", "Effective to"), Map.entry("features", "Included features"),
            Map.entry("featuresAdded", "Features added"), Map.entry("featuresRemoved", "Features removed"),
            Map.entry("limitsChanged", "Usage limits changed"), Map.entry("copiedFrom", "Copied from"),
            Map.entry("supersededBy", "Superseded by"), Map.entry("olderVersionsDeprecated", "Older versions deprecated"));

    public String statusTone(PlanStatus status) {
        if (status == null) {
            return "neutral";
        }
        return switch (status) {
            case ACTIVE -> "success";
            case DRAFT -> "primary";
            case DEPRECATED -> "warning";
            case ARCHIVED -> "neutral";
        };
    }

    public String status(PlanStatus status) {
        if (status == null) {
            return "—";
        }
        return switch (status) {
            case ACTIVE -> "Active";
            case DRAFT -> "Draft";
            case DEPRECATED -> "Deprecated";
            case ARCHIVED -> "Archived";
        };
    }

    /** "per month", "per quarter", "per year", "one-time". */
    public String per(BillingCycle cycle) {
        if (cycle == null) {
            return "";
        }
        return switch (cycle) {
            case MONTHLY -> "per month";
            case QUARTERLY -> "per quarter";
            case ANNUAL -> "per year";
            case ONE_TIME -> "one-time";
        };
    }

    public String cycle(BillingCycle cycle) {
        if (cycle == null) {
            return "—";
        }
        return switch (cycle) {
            case MONTHLY -> "Monthly";
            case QUARTERLY -> "Quarterly";
            case ANNUAL -> "Annual";
            case ONE_TIME -> "One-time";
        };
    }

    /** A module code as a heading ("STAFF_MANAGEMENT" → "Staff management"). */
    public String module(String code) {
        if (code == null || code.isBlank() || "GENERAL".equals(code)) {
            return "General";
        }
        String words = code.replace('_', ' ').toLowerCase(Locale.ROOT);
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    public String limit(Integer usageLimit) {
        return usageLimit == null ? "Unlimited" : String.format(Locale.ENGLISH, "%,d", usageLimit);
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

    public String auditAction(String action) {
        if (action == null) {
            return "Changed";
        }
        return switch (action) {
            case "CREATE" -> "Created";
            case "UPDATE" -> "Draft edited";
            case "STATUS_CHANGE" -> "Status changed";
            default -> action;
        };
    }
}
