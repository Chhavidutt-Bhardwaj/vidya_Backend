package com.vidya.web.app.onboarding;

import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.onboarding.entity.PerformerType;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.web.app.school.Labels;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Formatting helpers for the onboarding pages, exposed to templates as {@code ${ov}} (alongside the shared
 * {@code ${vh}}). Pure functions of their arguments; no data access.
 */
@Component
public class OnboardingViewHelper {

    /** Readable names of the audit actions the onboarding services record. */
    private static final Map<String, String> ACTIONS = Map.ofEntries(
            Map.entry("ONBOARDING_INITIATED", "Application started"),
            Map.entry("STEP_SAVED", "Application details saved"),
            Map.entry("ONBOARDING_SUBMITTED", "Application submitted"),
            Map.entry("ONBOARDING_VERIFIED", "Verification decision recorded"),
            Map.entry("ONBOARDING_APPROVED", "Application approved"),
            Map.entry("ONBOARDING_REJECTED", "Application rejected"),
            Map.entry("PLAN_SELECTED", "Plan selected"),
            Map.entry("PAYMENT_INITIATED", "Payment requested"),
            Map.entry("PAYMENT_COMPLETED", "Payment completed"),
            Map.entry("PAYMENT_WAIVED", "Payment waived"),
            Map.entry("TENANT_PROVISIONING_STARTED", "Provisioning started"),
            Map.entry("TENANT_PROVISIONING_COMPLETED", "Provisioning completed"),
            Map.entry("TENANT_PROVISIONING_FAILED", "Provisioning failed"),
            Map.entry("ADMIN_CREATED", "School administrator created"),
            Map.entry("SCHOOL_ACTIVATED", "School activated"));

    private static final Map<String, String> DETAIL_LABELS = Map.ofEntries(
            Map.entry("reason", "Reason"), Map.entry("notes", "Notes"), Map.entry("planCode", "Plan"),
            Map.entry("planVersion", "Plan version"), Map.entry("subscriptionCode", "Subscription"),
            Map.entry("discount", "Discount"), Map.entry("discountReason", "Discount reason"),
            Map.entry("transactionCode", "Transaction"), Map.entry("provider", "Provider"),
            Map.entry("reference", "Reference"), Map.entry("tenantCode", "Tenant"), Map.entry("stepName", "Step"),
            Map.entry("schoolCode", "School code"), Map.entry("source", "Source"), Map.entry("role", "Role"));

    public String action(String code) {
        if (code == null) {
            return "—";
        }
        String label = ACTIONS.get(code);
        return label != null ? label : Labels.of(code);
    }

    public String detailLabel(String key) {
        return DETAIL_LABELS.getOrDefault(key, Labels.of(key));
    }

    /** A status code stored as text in the audit trail ("PAYMENT_PENDING" becomes "Payment pending"). */
    public String status(String code) {
        return code == null ? null : Labels.of(code);
    }

    public String actor(String name, PerformerType type) {
        if (name != null) {
            return name;
        }
        return type == PerformerType.SYSTEM || type == null ? "System" : "Unknown user";
    }

    public String tone(Object status) {
        if (status instanceof OnboardingStatus s) {
            return switch (s) {
                case ACTIVE -> "success";
                case REJECTED, PROVISIONING_FAILED, FAILED -> "danger";
                case VERIFICATION_PENDING, PLAN_SELECTED, PAYMENT_PENDING -> "warning";
                case DRAFT, CANCELLED -> "neutral";
                default -> "primary";
            };
        }
        if (status instanceof PaymentStatus s) {
            return switch (s) {
                case SUCCESS -> "success";
                case INITIATED, PENDING -> "warning";
                case FAILED -> "danger";
                case REFUNDED, CANCELLED -> "neutral";
            };
        }
        if (status instanceof String s) {
            return switch (s) {
                case "COMPLETED" -> "success";
                case "FAILED" -> "danger";
                default -> "primary";
            };
        }
        return "neutral";
    }

    public String provider(PaymentProvider provider) {
        if (provider == null) {
            return "—";
        }
        return switch (provider) {
            case MANUAL -> "Offline (manual)";
            case RAZORPAY -> "Razorpay";
            case CASHFREE -> "Cashfree";
            case PAYU -> "PayU";
            case OTHER -> "Other gateway";
        };
    }
}
