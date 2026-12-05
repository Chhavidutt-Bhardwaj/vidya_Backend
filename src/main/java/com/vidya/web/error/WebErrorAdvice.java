package com.vidya.web.error;

import com.vidya.common.correlation.MdcKeys;
import com.vidya.common.exception.ResourceNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Friendly HTML error pages for the web UI's own controllers ({@code /app}, {@code /login},
 * {@code /logout}).
 *
 * <p>Without this, the project-wide {@code GlobalExceptionHandler} (a {@code @RestControllerAdvice}
 * for the REST API) would answer web pages with JSON. This advice runs first, but only for controllers
 * in the web packages, so API responses are unchanged.
 *
 * <p>The pages show no exception message, stack trace, SQL, session id or security detail. The
 * full error goes only to the server log, tagged with the request's correlation id, which the 500
 * page shows as a support reference.
 */
@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
@ControllerAdvice(basePackages = {"com.vidya.web.app", "com.vidya.web.auth", "com.vidya.web.error"})
public class WebErrorAdvice {

    @ExceptionHandler(AccessDeniedException.class)
    public ModelAndView forbidden(AccessDeniedException ex, HttpServletRequest request) {
        log.warn("[{}] Web access denied: {} {}", correlationId(), request.getMethod(), request.getRequestURI());
        return page(HttpStatus.FORBIDDEN);
    }

    @ExceptionHandler({WebPageNotFoundException.class, ResourceNotFoundException.class,
            NoResourceFoundException.class, NoHandlerFoundException.class})
    public ModelAndView notFound(Exception ex, HttpServletRequest request) {
        log.debug("[{}] Web page not found: {}", correlationId(), request.getRequestURI());
        return page(HttpStatus.NOT_FOUND);
    }

    @ExceptionHandler(Exception.class)
    public ModelAndView unexpected(Exception ex, HttpServletRequest request) {
        if (ex instanceof ErrorResponse errorResponse && errorResponse.getStatusCode().is4xxClientError()) {
            // Spring MVC request errors (bad parameter, wrong method, ...): keep their status.
            HttpStatus status = HttpStatus.resolve(errorResponse.getStatusCode().value());
            log.debug("[{}] Web request error {}: {}", correlationId(), errorResponse.getStatusCode(), request.getRequestURI());
            return page(status != null ? status : HttpStatus.BAD_REQUEST);
        }
        log.error("[{}] Unexpected error on web page {} {}", correlationId(), request.getMethod(),
                request.getRequestURI(), ex);
        ModelAndView mav = page(HttpStatus.INTERNAL_SERVER_ERROR);
        mav.addObject("reference", correlationId());
        return mav;
    }

    /** error/403, error/404, error/500, or error/4xx for any other client error. */
    static ModelAndView page(HttpStatus status) {
        String view = switch (status.value()) {
            case 403, 404, 500 -> "error/" + status.value();
            default -> status.is4xxClientError() ? "error/4xx" : "error/500";
        };
        ModelAndView mav = new ModelAndView(view);
        mav.setStatus(status);
        mav.addObject("status", status.value());
        return mav;
    }

    private static String correlationId() {
        return MDC.get(MdcKeys.CORRELATION_ID);
    }
}
