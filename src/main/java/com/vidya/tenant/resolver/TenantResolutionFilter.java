package com.vidya.tenant.resolver;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.vidya.common.api.ApiResponse;
import com.vidya.common.api.ApiResponseCode;
import com.vidya.common.correlation.MdcKeys;
import com.vidya.security.service.TenantAuthorizationService;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.tenant.context.TenantContext;
import com.vidya.tenant.registry.TenantRegistration;
import com.vidya.tenant.registry.TenantRegistryService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Set;

/**
 * Resolves and validates the current request's tenant context.
 *
 * <p><strong>Security contract:</strong> The {@code X-Tenant-ID} header is treated
 * as an UNTRUSTED hint, not as authorization. The actual validation is:
 *
 * <ol>
 *   <li>Extract {@code X-Tenant-ID} from the request header (untrusted)</li>
 *   <li>Get the authenticated user from the Spring SecurityContext</li>
 *   <li>Verify the tenant exists and is ACTIVE in the registry</li>
 *   <li>Verify the authenticated user has permission to access that tenant</li>
 *   <li>Set {@link TenantContext#setTenantCode(String)}</li>
 *   <li>Put tenantId into MDC for structured logging</li>
 *   <li>Clear everything in a {@code finally} block</li>
 * </ol>
 *
 * <p><strong>Refusals</strong> are answered here, not thrown: an exception thrown from a servlet filter
 * never reaches {@code GlobalExceptionHandler}, so a real container turned it into a generic error.
 * See {@link Rejection} for the status and code of each case. API requests get the usual
 * {@link ApiResponse} JSON; web pages ({@code /app/**}) get the friendly HTML error page through
 * {@code sendError}. Messages are fixed texts (never an exception message, tenant code or SQL).
 * A refused request never reaches the rest of the filter chain, even if writing the response fails.
 */
@Component
@Order(3)
public class TenantResolutionFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TenantResolutionFilter.class);

    public static final String TENANT_HEADER = "X-Tenant-ID";

    /**
     * URL prefixes that do NOT require tenant resolution.
     * Requests to these paths are master-DB-only operations.
     */
    private static final Set<String> TENANT_EXEMPT_PREFIXES = Set.of(
            "/api/v1/auth/",
            "/api/v1/onboarding",
            "/api/v1/subscription-plans",
            "/api/v1/school-subscriptions",
            "/api/v1/communities",
            "/api/v1/schools",
            "/api/v1/payments",
            "/api/v1/admin",
            "/api/v1/platform",
            "/api/v1/webhooks",
            "/actuator",
            "/v3/api-docs",
            "/swagger-ui",
            // Web UI: sign-in/out and static files use the master DB only, so a suspended or
            // missing tenant must never stop a user from signing out. (/app/** still resolves.)
            "/login",
            "/logout",
            "/vendor/",
            "/assets/"
    );

    /** Why a request was refused, and how each refusal is answered. */
    enum Rejection {
        /** Unknown tenant code. */
        NOT_FOUND(HttpServletResponse.SC_NOT_FOUND, ApiResponseCode.TENANT_NOT_FOUND,
                "The requested school could not be found."),
        /** Tenant SUSPENDED: same 403 + code as GlobalExceptionHandler gives for a suspended tenant. */
        SUSPENDED(HttpServletResponse.SC_FORBIDDEN, ApiResponseCode.TENANT_SUSPENDED,
                "This school's access is currently suspended. Please contact Vidya support."),
        /** Tenant DEACTIVATED, ARCHIVED or not yet provisioned. */
        INACTIVE(HttpServletResponse.SC_FORBIDDEN, ApiResponseCode.TENANT_ACCESS_DENIED,
                "This school's account is not active."),
        /** The user does not belong to the tenant (e.g. a forged X-Tenant-ID). */
        ACCESS_DENIED(HttpServletResponse.SC_FORBIDDEN, ApiResponseCode.TENANT_ACCESS_DENIED,
                "You do not have access to this school.");

        final int status;
        final String code;
        final String message;

        Rejection(int status, String code, String message) {
            this.status = status;
            this.code = code;
            this.message = message;
        }
    }

    private final TenantRegistryService tenantRegistryService;
    private final TenantAuthorizationService tenantAuthorizationService;
    private final ObjectMapper objectMapper;

    @Autowired
    public TenantResolutionFilter(TenantRegistryService tenantRegistryService,
                                  TenantAuthorizationService tenantAuthorizationService,
                                  ObjectMapper objectMapper) {
        this.tenantRegistryService = tenantRegistryService;
        this.tenantAuthorizationService = tenantAuthorizationService;
        this.objectMapper = objectMapper;
    }

    /** For tests that build the filter by hand. */
    public TenantResolutionFilter(TenantRegistryService tenantRegistryService,
                                  TenantAuthorizationService tenantAuthorizationService) {
        this(tenantRegistryService, tenantAuthorizationService, JsonMapper.builder().findAndAddModules().build());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain)
            throws ServletException, IOException {

        try {
            if (isTenantExemptPath(request.getRequestURI())) {
                filterChain.doFilter(request, response);
                return;
            }

            // ── Authentication check ──────────────────────────────────────────
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            PlatformUserDetails userDetails = null;
            if (authentication != null && authentication.isAuthenticated()
                    && authentication.getPrincipal() instanceof PlatformUserDetails pud) {
                userDetails = pud;
            }

            // Resolve tenant code from header or authenticated user token/profile
            final String tenantCode = resolveTenantCode(request, userDetails);

            // For Community users or Platform users operating on Master DB, or unauthenticated requests,
            // continue without setting tenant context (defaults to Master DB).
            if (tenantCode == null || tenantCode.isBlank()) {
                filterChain.doFilter(request, response);
                return;
            }

            // Unauthenticated request with a tenant code — cannot establish tenant context
            if (userDetails == null) {
                filterChain.doFilter(request, response);
                return;
            }

            // ── Tenant registry lookup ────────────────────────────────────────
            TenantRegistration registration = tenantRegistryService.findByTenantCode(tenantCode).orElse(null);
            if (registration == null) {
                reject(request, response, Rejection.NOT_FOUND, tenantCode, userDetails);
                return;
            }

            // ── Status check ──────────────────────────────────────────────────
            if (registration.isSuspended()) {
                reject(request, response, Rejection.SUSPENDED, tenantCode, userDetails);
                return;
            }

            if (!registration.isAccessible()) {
                reject(request, response, Rejection.INACTIVE, tenantCode, userDetails);
                return;
            }

            // ── Access control validation via TenantAuthorizationService ───────
            boolean hasAccess = tenantAuthorizationService.canAccessTenant(userDetails.getUserId(), tenantCode);

            if (!hasAccess) {
                reject(request, response, Rejection.ACCESS_DENIED, tenantCode, userDetails);
                return;
            }

            // ── Set context ───────────────────────────────────────────────────
            TenantContext.setTenantCode(tenantCode);
            MDC.put(MdcKeys.TENANT_ID, tenantCode);
            if (registration.schoolId() != null) {
                MDC.put(MdcKeys.SCHOOL_ID, registration.schoolId().toString());
            }

            log.debug("Tenant context established: [{}]", tenantCode);

            filterChain.doFilter(request, response);

        } finally {
            // CRITICAL: always clear tenant context regardless of outcome
            TenantContext.clear();
            MDC.remove(MdcKeys.TENANT_ID);
            MDC.remove(MdcKeys.SCHOOL_ID);
        }
    }

    /**
     * Answers a refused request. The caller returns right after, so the request never reaches the rest
     * of the chain; if writing the answer fails, the exception propagates (still without the chain).
     */
    private void reject(HttpServletRequest request, HttpServletResponse response, Rejection rejection,
                        String tenantCode, PlatformUserDetails user) throws IOException {
        String correlationId = MDC.get(MdcKeys.CORRELATION_ID);
        log.warn("[{}] Tenant request refused ({}): user [{}] role [{}] tenant [{}] path [{}]",
                correlationId, rejection, user.getUserId(), user.getPlatformRole(), tenantCode,
                request.getRequestURI());

        if (isWebPage(request)) {
            // Rendered by the container's error dispatch as the web error page (templates/error/*).
            response.sendError(rejection.status);
            return;
        }
        response.setStatus(rejection.status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(objectMapper.writeValueAsString(
                ApiResponse.<Void>error(rejection.code, rejection.message).withCorrelationId(correlationId)));
        response.getWriter().flush();
    }

    /** Web UI pages (server-rendered HTML), as opposed to the JSON API. */
    private static boolean isWebPage(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return false;
        }
        String contextPath = request.getContextPath();
        String path = contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)
                ? uri.substring(contextPath.length()) : uri;
        return path.equals("/app") || path.startsWith("/app/");
    }

    private boolean isTenantExemptPath(String uri) {
        for (String prefix : TENANT_EXEMPT_PREFIXES) {
            if (uri.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private String resolveTenantCode(HttpServletRequest request, PlatformUserDetails userDetails) {
        String headerTenant = request.getHeader(TENANT_HEADER);
        if (headerTenant != null && !headerTenant.isBlank()) {
            return headerTenant.trim();
        }
        if (userDetails != null) {
            if (userDetails.getTenantCode() != null && !userDetails.getTenantCode().isBlank()) {
                return userDetails.getTenantCode().trim();
            }
            if (userDetails.getSchoolId() != null) {
                return tenantRegistryService.findBySchoolId(userDetails.getSchoolId())
                        .map(TenantRegistration::tenantCode)
                        .orElse(null);
            }
        }
        return null;
    }
}
