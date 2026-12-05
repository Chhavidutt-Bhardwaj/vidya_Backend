package com.vidya.master.community.security;

/**
 * Masks identity and financial numbers (PAN, Aadhaar, bank account numbers) before they leave the service.
 *
 * <p>Only the last four characters stay visible; values of four characters or fewer are fully masked. The
 * mask character {@code *} is invalid in PAN and Aadhaar, so sending a masked value back fails validation
 * and can never overwrite the stored value.
 */
public final class SensitiveDataMasking {

    static final int VISIBLE = 4;
    static final char MASK = '*';

    /** The masked value, or {@code null} when the value is {@code null}. */
    public static String mask(String value) {
        if (value == null) {
            return null;
        }
        int length = value.length();
        if (length <= VISIBLE) {
            return String.valueOf(MASK).repeat(Math.max(length, 1));
        }
        return String.valueOf(MASK).repeat(length - VISIBLE) + value.substring(length - VISIBLE);
    }

    private SensitiveDataMasking() {
    }
}
