package com.vidya.web.app.school;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.master.school.dto.SchoolResponse;
import com.vidya.master.school.service.SchoolService;
import com.vidya.web.error.WebPageNotFoundException;
import com.vidya.web.layout.WebNavigation;
import com.vidya.web.layout.WebPage;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Shared pieces of the School Management pages: loading a school by code, headers, redirects, messages. */
@Component
@RequiredArgsConstructor
public class SchoolPages {

    public static final String NAV_KEY = "schools";
    public static final String LIST_PATH = "/app/schools";

    /** Tabs of the school detail page, in display order. */
    public static final List<String> TABS = List.of(
            "overview", "branches", "contacts", "addresses", "boards", "documents", "relationships", "subscription");
    private static final Set<String> TAB_SET = Set.copyOf(TABS);

    /** School codes are generated as {@code SCH-XXXXXXXX}; anything outside this shape is never looked up. */
    private static final Pattern CODE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,49}$");

    private final SchoolService schoolService;

    /** The school with this code, or a 404 page. */
    public SchoolResponse load(String code) {
        if (code == null || !CODE.matcher(code).matches()) {
            throw new WebPageNotFoundException();
        }
        return schoolService.getSchoolByCode(code);
    }

    public static String tab(String requested) {
        return requested != null && TAB_SET.contains(requested) ? requested : "overview";
    }

    /** Path of a school's detail page on the given tab. Built from the stored code, never from raw input. */
    public static String detailPath(SchoolResponse school, String tab) {
        UriComponentsBuilder b = UriComponentsBuilder.fromPath(LIST_PATH).pathSegment(school.schoolCode());
        if (tab != null && !"overview".equals(tab)) {
            b.queryParam("tab", tab);
        }
        return b.encode().build().toUriString();
    }

    public static String redirectTo(SchoolResponse school, String tab) {
        return "redirect:" + detailPath(school, tab);
    }

    /** Page header for a page under a school. {@code current} null = the school detail page itself. */
    public static WebPage page(SchoolResponse school, String title, String subtitle, String current) {
        List<WebPage.Crumb> crumbs = new ArrayList<>();
        crumbs.add(new WebPage.Crumb("Schools", LIST_PATH));
        crumbs.add(new WebPage.Crumb(school.schoolName(), current == null ? null : detailPath(school, null)));
        if (current != null) {
            crumbs.add(new WebPage.Crumb(current, null));
        }
        return new WebPage("School management", title, subtitle, NAV_KEY, List.copyOf(crumbs));
    }

    /**
     * A message that is safe to show for a refused change. Business rule messages are written for users;
     * anything else gets a generic text (details stay in the server log).
     */
    public static String messageFor(RuntimeException ex) {
        if (ex instanceof InvalidStateTransitionException) {
            return "That change is not allowed from the record's current status.";
        }
        if (ex instanceof DuplicateResourceException || ex instanceof BusinessException) {
            String message = ex.getMessage();
            return message == null || message.isBlank() || message.length() > 300
                    ? "The change could not be saved." : message;
        }
        return "The change could not be saved.";
    }
}
