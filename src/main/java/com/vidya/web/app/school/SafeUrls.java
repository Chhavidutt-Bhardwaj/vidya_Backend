package com.vidya.web.app.school;

import java.net.URI;
import java.util.Locale;

/**
 * Decides whether a stored URL (document file, affiliation letter) may be rendered as a link.
 * Only absolute {@code http}/{@code https} URLs with a host qualify; anything else ({@code javascript:},
 * {@code data:}, relative paths, malformed values) is shown as plain text only.
 */
public final class SafeUrls {

    private SafeUrls() {
    }

    /** The URL if it is safe to link to, otherwise {@code null}. */
    public static String linkable(String url) {
        if (url == null || url.isBlank() || url.length() > 2000) {
            return null;
        }
        String trimmed = url.trim();
        try {
            URI uri = new URI(trimmed);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if ((scheme.equals("http") || scheme.equals("https")) && uri.getHost() != null && !uri.getHost().isBlank()) {
                return trimmed;
            }
        } catch (Exception malformed) {
            return null;
        }
        return null;
    }
}
