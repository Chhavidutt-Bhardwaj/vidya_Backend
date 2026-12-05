package com.vidya.web.error;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * Catches {@code /app/...} paths that no page handles, so they get the web 404 page instead of the
 * REST API's JSON "not found" response. Real pages always win: Spring picks the most specific
 * mapping, and {@code /app/**} is the least specific one.
 *
 * <p>The web chain still requires sign-in first, so signed-out visitors are sent to the login page
 * and cannot probe which pages exist.
 */
@Controller
public class WebNotFoundController {

    @RequestMapping("/app/**")
    public String unknownAppPage() {
        throw new WebPageNotFoundException();
    }
}
