package com.vidya.web.error;

/** A web UI page that does not exist; rendered as the 404 page by {@link WebErrorAdvice}. */
public class WebPageNotFoundException extends RuntimeException {

    public WebPageNotFoundException() {
        super("Web page not found", null, false, false);
    }
}
