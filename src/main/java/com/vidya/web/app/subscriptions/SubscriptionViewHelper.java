package com.vidya.web.app.subscriptions;

import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Report;
import com.vidya.master.subscription.management.SubscriptionManagementViews.Source;
import org.springframework.stereotype.Component;

import java.util.Map;

/** Display labels of the school subscription pages (exposed to templates as {@code sv}); nothing here decides anything. */
@Component
public class SubscriptionViewHelper {

    private static final Map<String, String> AUDIT_KEYS = Map.ofEntries(
            Map.entry("code", "Subscription"), Map.entry("school", "School"), Map.entry("plan", "Plan"),
            Map.entry("status", "Status"), Map.entry("billingCycle", "Billing period"), Map.entry("baseAmount", "Base amount"),
            Map.entry("discountAmount", "Discount"), Map.entry("discountReason", "Discount reason"),
            Map.entry("taxAmount", "GST"), Map.entry("finalAmount", "Total"), Map.entry("currency", "Currency"),
            Map.entry("startDate", "Start"), Map.entry("endDate", "End"), Map.entry("trialEndDate", "Trial ends"),
            Map.entry("autoRenew", "Auto-renew"), Map.entry("origin", "Created by"), Map.entry("reason", "Reason"),
            Map.entry("renewedFrom", "Renewal of"), Map.entry("renewedBy", "Renewed as"), Map.entry("replacedBy", "Replaced by"),
            Map.entry("featureCode", "Feature"), Map.entry("enabled", "Enabled"), Map.entry("usageLimit", "Usage limit"),
            Map.entry("notes", "Notes"), Map.entry("subscription", "Current subscription"));

    public String statusTone(SubscriptionStatus status) {
        if (status == null) {
            return "neutral";
        }
        return switch (status) {
            case ACTIVE -> "success";
            case TRIAL -> "primary";
            case PAYMENT_PENDING, PAST_DUE, SUSPENDED -> "warning";
            case EXPIRED, CANCELLED -> "neutral";
        };
    }

    public String status(SubscriptionStatus status) {
        if (status == null) {
            return "—";
        }
        return switch (status) {
            case TRIAL -> "Trial";
            case ACTIVE -> "Active";
            case PAYMENT_PENDING -> "Payment pending";
            case PAST_DUE -> "Past due";
            case SUSPENDED -> "Suspended";
            case EXPIRED -> "Expired";
            case CANCELLED -> "Cancelled";
        };
    }

    public String report(Report report) {
        if (report == null) {
            return "—";
        }
        return switch (report) {
            case PAST_END -> "Past end date";
            case TRIAL_ENDED -> "Trial ended";
            case ENDING_SOON -> "Ending within 30 days";
        };
    }

    public String source(Source source) {
        if (source == null) {
            return "—";
        }
        return switch (source) {
            case PLAN -> "Plan";
            case OVERRIDE -> "School override";
            case NONE -> "Not granted";
            case INACTIVE -> "Inactive in catalogue";
        };
    }

    public String sourceTone(Source source) {
        if (source == null) {
            return "neutral";
        }
        return switch (source) {
            case PLAN -> "success";
            case OVERRIDE -> "primary";
            case NONE, INACTIVE -> "neutral";
        };
    }

    public String paymentTone(PaymentStatus status) {
        if (status == null) {
            return "neutral";
        }
        return switch (status.name()) {
            case "SUCCESS" -> "success";
            case "FAILED", "CANCELLED" -> "danger";
            case "REFUNDED", "PARTIALLY_REFUNDED" -> "neutral";
            default -> "warning";
        };
    }

    public String auditAction(String action) {
        if (action == null) {
            return "Change";
        }
        return switch (action) {
            case "CREATE" -> "Created";
            case "UPDATE" -> "Updated";
            case "STATUS_CHANGE" -> "Status changed";
            case "OVERRIDE_CREATE" -> "Feature override added";
            case "OVERRIDE_UPDATE" -> "Feature override changed";
            case "OVERRIDE_DELETE" -> "Feature override removed";
            default -> action;
        };
    }

    /** "Before: status" → "Before: Status"; unknown keys are shown as they are. */
    public String auditKey(String key) {
        if (key == null) {
            return "";
        }
        if (key.startsWith("Before: ")) {
            return "Before: " + AUDIT_KEYS.getOrDefault(key.substring(8), key.substring(8));
        }
        return AUDIT_KEYS.getOrDefault(key, key);
    }
}
