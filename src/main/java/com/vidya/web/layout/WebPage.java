package com.vidya.web.layout;

import java.util.List;

/**
 * Page header shown by the shared layout: small label, title, subtitle, breadcrumbs, and which
 * sidebar entry is highlighted. Each page's controller adds one as the {@code page} model attribute.
 *
 * @param activeNav key of the highlighted {@link WebNavigation.Item}
 */
public record WebPage(String eyebrow, String title, String subtitle, String activeNav, List<Crumb> breadcrumbs) {

    /** One breadcrumb; {@code href} is {@code null} for the current page. */
    public record Crumb(String label, String href) {
    }
}
