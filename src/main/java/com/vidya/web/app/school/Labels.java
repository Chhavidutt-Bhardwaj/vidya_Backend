package com.vidya.web.app.school;

import java.util.Locale;
import java.util.Set;

/** Readable labels for enum codes: {@code SENIOR_SECONDARY} becomes "Senior secondary". */
public final class Labels {

    private Labels() {
    }

    public static String of(Enum<?> value) {
        return value == null ? null : of(value.name());
    }

    /** Words kept in capitals ("FIRE_SAFETY_NOC" becomes "Fire safety NOC"). */
    private static final Set<String> ACRONYMS = Set.of("NOC", "CBSE", "ICSE", "HBSE", "IB", "IGCSE", "RM", "PAN", "GST",
            "GSTIN", "TAN", "UDISE", "ID");

    public static String of(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String[] words = code.trim().split("[_\\s]+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            String upper = w.toUpperCase(Locale.ROOT);
            String out = ACRONYMS.contains(upper) ? upper : w.toLowerCase(Locale.ROOT);
            if (i == 0 && !ACRONYMS.contains(upper) && !out.isEmpty()) {
                out = Character.toUpperCase(out.charAt(0)) + out.substring(1);
            }
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(out);
        }
        return sb.toString();
    }
}
