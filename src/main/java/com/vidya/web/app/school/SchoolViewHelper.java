package com.vidya.web.app.school;

import com.vidya.master.school.entity.BranchStatus;
import com.vidya.master.school.entity.DocumentVerificationStatus;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.master.tenant.entity.TenantStatus;
import org.springframework.stereotype.Component;

/**
 * Formatting helpers for the school pages, exposed to templates as {@code ${vh}} (Thymeleaf 3.1 does not
 * allow static class access from templates). Pure functions of their arguments; no data access.
 */
@Component
public class SchoolViewHelper {

    /** Readable label for an enum or code; "—" for null. */
    public String label(Object value) {
        if (value == null) {
            return "—";
        }
        String label = value instanceof Enum<?> e ? Labels.of(e) : Labels.of(String.valueOf(value));
        return label == null ? "—" : label;
    }

    private static final java.time.ZoneId ZONE = java.time.ZoneId.of("Asia/Kolkata");
    private static final java.time.format.DateTimeFormatter DATE =
            java.time.format.DateTimeFormatter.ofPattern("dd MMM yyyy", java.util.Locale.ENGLISH);
    private static final java.time.format.DateTimeFormatter DATE_TIME =
            java.time.format.DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm", java.util.Locale.ENGLISH);

    /** A date (Instant shown in India time), or "—". */
    public String date(Object value) {
        if (value instanceof java.time.Instant i) {
            return DATE.format(i.atZone(ZONE));
        }
        if (value instanceof java.time.LocalDate d) {
            return DATE.format(d);
        }
        return "—";
    }

    /** Date and time (India time), or "—". */
    public String dateTime(java.time.Instant value) {
        return value == null ? "—" : DATE_TIME.format(value.atZone(ZONE)) + " IST";
    }

    /** Money with its currency code, e.g. "INR 12,500.00"; "—" when absent. */
    public String money(java.math.BigDecimal amount, String currency) {
        if (amount == null) {
            return "—";
        }
        java.text.DecimalFormat f = new java.text.DecimalFormat("#,##0.00",
                java.text.DecimalFormatSymbols.getInstance(java.util.Locale.ENGLISH));
        return (currency == null ? "" : currency + " ") + f.format(amount);
    }

    /** Up to two initials of a name, for the avatar mark ("Delhi Heritage Public School" -> "DH"). */
    public String initials(String name) {
        if (name == null || name.isBlank()) {
            return "?";
        }
        StringBuilder sb = new StringBuilder(2);
        for (String word : name.trim().split("\\s+")) {
            if (!word.isEmpty() && Character.isLetterOrDigit(word.charAt(0))) {
                sb.append(Character.toUpperCase(word.charAt(0)));
                if (sb.length() == 2) {
                    break;
                }
            }
        }
        return sb.length() == 0 ? "?" : sb.toString();
    }

    /** The non-blank parts joined with ", ", or "—" when there are none. */
    public String join(String... parts) {
        String joined = java.util.Arrays.stream(parts == null ? new String[0] : parts)
                .filter(p -> p != null && !p.isBlank())
                .collect(java.util.stream.Collectors.joining(", "));
        return joined.isEmpty() ? "—" : joined;
    }

    /** The URL if it may be rendered as a link (http/https only), otherwise {@code null}. */
    public String link(String url) {
        return SafeUrls.linkable(url);
    }

    /** Colour tone of a status pill: primary, success, warning, danger or neutral. */
    public String tone(Object status) {
        if (status instanceof SchoolStatus s) {
            return switch (s) {
                case ACTIVE -> "success";
                case SUSPENDED -> "warning";
                case DEACTIVATED -> "danger";
                case VERIFIED, PENDING -> "primary";
                case DRAFT, ARCHIVED -> "neutral";
            };
        }
        if (status instanceof SubscriptionStatus s) {
            return switch (s) {
                case ACTIVE -> "success";
                case TRIAL -> "primary";
                case PAST_DUE, PAYMENT_PENDING, SUSPENDED -> "warning";
                case EXPIRED, CANCELLED -> "neutral";
            };
        }
        if (status instanceof DocumentVerificationStatus s) {
            return switch (s) {
                case VERIFIED -> "success";
                case PENDING -> "warning";
                case REJECTED -> "danger";
            };
        }
        if (status instanceof BranchStatus s) {
            return s == BranchStatus.ACTIVE ? "success" : "neutral";
        }
        if (status instanceof TenantStatus s) {
            return switch (s) {
                case ACTIVE -> "success";
                case SUSPENDED -> "warning";
                case DEACTIVATED -> "danger";
                default -> "neutral";
            };
        }
        return "neutral";
    }

    /** Verb shown on the button for a status change. */
    public String statusAction(SchoolStatus target) {
        if (target == null) {
            return "Change status";
        }
        return switch (target) {
            case SUSPENDED -> "Suspend school";
            case ACTIVE -> "Reactivate school";
            case DEACTIVATED -> "Deactivate school";
            case ARCHIVED -> "Archive school";
            default -> "Change status";
        };
    }

    /** What a status change does, shown in its confirmation dialog. */
    public String statusEffect(SchoolStatus target) {
        if (target == null) {
            return "";
        }
        return switch (target) {
            case SUSPENDED -> "All users of this school lose access until it is reactivated. Its data is kept.";
            case ACTIVE -> "Users of this school regain access, provided the school's tenant was suspended and nothing else blocks it.";
            case DEACTIVATED -> "All users of this school lose access. A deactivated school can only be archived afterwards; it cannot be reactivated here.";
            case ARCHIVED -> "The school is archived permanently. This cannot be undone here.";
            default -> "";
        };
    }
}
