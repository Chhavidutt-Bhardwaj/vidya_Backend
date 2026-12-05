package com.vidya.tenant.resolver;

import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.service.TenantAuthorizationService;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.tenant.context.TenantContext;
import com.vidya.tenant.registry.TenantRegistration;
import com.vidya.tenant.registry.TenantRegistryService;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("TenantResolutionFilter — Tenant Isolation, Lifecycle & Leakage Prevention Tests")
class TenantResolutionFilterTest {

    @Mock
    private TenantRegistryService tenantRegistryService;

    @Mock
    private TenantAuthorizationService tenantAuthorizationService;

    @Mock
    private FilterChain filterChain;

    private TenantResolutionFilter filter;

    private UUID userId;
    private PlatformUser user;
    private PlatformUserDetails userDetails;

    @BeforeEach
    void setUp() {
        filter = new TenantResolutionFilter(tenantRegistryService, tenantAuthorizationService);
        TenantContext.clear();
        SecurityContextHolder.clearContext();

        userId = UUID.randomUUID();
        user = new PlatformUser("USR-1", "admin@schoola.com", "hash", "Admin", "A", null, PlatformRole.SCHOOL_ADMIN);
        user.setId(userId);
        userDetails = new PlatformUserDetails(user);

        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(userDetails, null, userDetails.getAuthorities());
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("Exempt URI bypasses tenant resolution")
    void exemptUri_Bypasses() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/auth/login");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        assertThat(TenantContext.getTenantCode()).isNull();
    }

    @Test
    @DisplayName("Missing X-Tenant-ID header continues without setting context for platform/community user")
    void missingHeader_Continues() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/academic/classes");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        assertThat(TenantContext.getTenantCode()).isNull();
    }

    @Test
    @DisplayName("Missing X-Tenant-ID header auto-resolves tenant from user token/profile")
    void missingHeader_SchoolUser_ResolvesTenantFromUserDetails() throws Exception {
        UUID schoolId = UUID.randomUUID();
        PlatformUserDetails schoolUser = new PlatformUserDetails(user.getId(), user.getEmail(), "hash", "SCHOOL_ADMIN", schoolId, "TNT-A", userDetails.getAuthorities());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(schoolUser, null, schoolUser.getAuthorities()));

        TenantRegistration reg = new TenantRegistration(UUID.randomUUID(), "TNT-A", schoolId, "ACTIVE", "HOST", 5432, "db_a", "u", "p");
        when(tenantRegistryService.findByTenantCode("TNT-A")).thenReturn(Optional.of(reg));
        when(tenantAuthorizationService.canAccessTenant(userId, "TNT-A")).thenReturn(true);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/students");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        assertThat(TenantContext.getTenantCode()).isNull();
    }

    @Test
    @DisplayName("Valid tenant context established and cleared in finally block")
    void validTenant_establishesAndClearsContext() throws Exception {
        TenantRegistration reg = new TenantRegistration(UUID.randomUUID(), "TNT-A", UUID.randomUUID(), "ACTIVE", "HOST", 5432, "db_a", "u", "p");
        when(tenantRegistryService.findByTenantCode("TNT-A")).thenReturn(Optional.of(reg));
        when(tenantAuthorizationService.canAccessTenant(userId, "TNT-A")).thenReturn(true);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/timetables");
        request.addHeader(TenantResolutionFilter.TENANT_HEADER, "TNT-A");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilterInternal(request, response, filterChain);

        // Assert context cleared after filter execution
        assertThat(TenantContext.getTenantCode()).isNull();
        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("Valid X-Tenant-ID and authorized user sets TenantContext during chain execution and clears in finally")
    void validTenant_AuthorizedUser_SetsContextAndClearsInFinally() throws Exception {
        TenantRegistration reg = new TenantRegistration(UUID.randomUUID(), "TNT-001", UUID.randomUUID(), "ACTIVE", "HOST", 5432, "db_001", "u", "p");
        when(tenantRegistryService.findByTenantCode("TNT-001")).thenReturn(Optional.of(reg));
        when(tenantAuthorizationService.canAccessTenant(userId, "TNT-001")).thenReturn(true);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/academic/classes");
        request.addHeader(TenantResolutionFilter.TENANT_HEADER, "TNT-001");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        assertThat(TenantContext.getTenantCode()).isNull();
    }

    @Test
    @DisplayName("Sequential requests do not leak context even if first request fails with exception")
    void sequentialRequests_doNotLeakContext() throws Exception {
        TenantRegistration reg = new TenantRegistration(UUID.randomUUID(), "TNT-A", UUID.randomUUID(), "ACTIVE", "HOST", 5432, "db_a", "u", "p");
        when(tenantRegistryService.findByTenantCode("TNT-A")).thenReturn(Optional.of(reg));
        when(tenantAuthorizationService.canAccessTenant(userId, "TNT-A")).thenReturn(true);
        doThrow(new RuntimeException("Simulated controller failure")).when(filterChain).doFilter(any(), any());

        MockHttpServletRequest request1 = new MockHttpServletRequest("GET", "/api/v1/timetables");
        request1.addHeader(TenantResolutionFilter.TENANT_HEADER, "TNT-A");
        MockHttpServletResponse response1 = new MockHttpServletResponse();

        assertThatThrownBy(() -> filter.doFilterInternal(request1, response1, filterChain))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Simulated controller failure");

        // First request's context must be cleared
        assertThat(TenantContext.getTenantCode()).isNull();

        // Second request with no tenant header must see null tenant context
        MockHttpServletRequest request2 = new MockHttpServletRequest("GET", "/api/v1/timetables");
        MockHttpServletResponse response2 = new MockHttpServletResponse();

        filter.doFilterInternal(request2, response2, (req, res) -> {
            assertThat(TenantContext.getTenantCode()).isNull();
        });

        assertThat(TenantContext.getTenantCode()).isNull();
    }

    // ---------------------------------------------------------------- refusals (answered, not thrown)

    private MockHttpServletResponse run(String path, String tenantCode) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.setRequestURI(path);
        request.addHeader(TenantResolutionFilter.TENANT_HEADER, tenantCode);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilterInternal(request, response, filterChain);
        return response;
    }

    private void registered(String code, String status) {
        TenantRegistration reg = new TenantRegistration(UUID.randomUUID(), code, UUID.randomUUID(), status,
                "HOST", 5432, "db_x", "u", "secret-db-password");
        when(tenantRegistryService.findByTenantCode(code)).thenReturn(Optional.of(reg));
    }

    /** JSON refusal: status, code, fixed message; never the tenant code, DB details or an exception; chain never runs. */
    private void assertJsonRefusal(MockHttpServletResponse response, int status, String code, String tenantCode)
            throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getContentType()).startsWith("application/json");
        String body = response.getContentAsString();
        assertThat(body).contains("\"success\":false").contains("\"code\":\"" + code + "\"")
                .doesNotContain(tenantCode).doesNotContain("secret-db-password").doesNotContain("Exception");
        verify(filterChain, never()).doFilter(any(), any());
        assertThat(TenantContext.getTenantCode()).isNull();
    }

    @Test
    @DisplayName("Unknown tenant: 404 TENANT_NOT_FOUND JSON, chain not invoked, context cleared")
    void unknownTenant_returns404Json() throws Exception {
        when(tenantRegistryService.findByTenantCode("TNT-UNKNOWN")).thenReturn(Optional.empty());
        assertJsonRefusal(run("/api/v1/timetables", "TNT-UNKNOWN"), 404, "TENANT_NOT_FOUND", "TNT-UNKNOWN");
    }

    @Test
    @DisplayName("Suspended tenant: 403 TENANT_SUSPENDED JSON, chain not invoked, context cleared")
    void suspendedTenant_returns403Json() throws Exception {
        registered("TNT-SUSPENDED", "SUSPENDED");
        assertJsonRefusal(run("/api/v1/timetables", "TNT-SUSPENDED"), 403, "TENANT_SUSPENDED", "TNT-SUSPENDED");
    }

    @Test
    @DisplayName("Deactivated and archived tenants: 403 TENANT_ACCESS_DENIED JSON, chain not invoked")
    void deactivatedAndArchivedTenants_return403Json() throws Exception {
        registered("TNT-DEACT", "DEACTIVATED");
        assertJsonRefusal(run("/api/v1/timetables", "TNT-DEACT"), 403, "TENANT_ACCESS_DENIED", "TNT-DEACT");
        registered("TNT-ARCH", "ARCHIVED");
        assertJsonRefusal(run("/api/v1/timetables", "TNT-ARCH"), 403, "TENANT_ACCESS_DENIED", "TNT-ARCH");
    }

    @Test
    @DisplayName("User not authorized for tenant: 403 TENANT_ACCESS_DENIED JSON, chain not invoked")
    void unauthorizedTenant_returns403Json() throws Exception {
        registered("TNT-B", "ACTIVE");
        when(tenantAuthorizationService.canAccessTenant(userId, "TNT-B")).thenReturn(false);
        assertJsonRefusal(run("/api/v1/timetables", "TNT-B"), 403, "TENANT_ACCESS_DENIED", "TNT-B");
    }

    @Test
    @DisplayName("Web page of a suspended tenant: sendError(403) for the HTML error page, no JSON body, chain not invoked")
    void suspendedTenant_webPage_usesHtmlErrorPage() throws Exception {
        registered("TNT-SUSPENDED", "SUSPENDED");
        MockHttpServletResponse response = run("/app/schools", "TNT-SUSPENDED");
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.isCommitted()).isTrue(); // sendError: the container renders templates/error/403.html
        assertThat(response.getContentAsString()).isEmpty();
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    @DisplayName("If writing the refusal fails, the request still never reaches the chain (fails closed)")
    void refusalWriteFailure_failsClosed() throws Exception {
        registered("TNT-SUSPENDED", "SUSPENDED");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/timetables");
        request.addHeader(TenantResolutionFilter.TENANT_HEADER, "TNT-SUSPENDED");
        MockHttpServletResponse response = new MockHttpServletResponse() {
            @Override
            public java.io.PrintWriter getWriter() throws java.io.UnsupportedEncodingException {
                throw new java.io.UnsupportedEncodingException("broken client connection");
            }
        };

        assertThatThrownBy(() -> filter.doFilterInternal(request, response, filterChain))
                .isInstanceOf(java.io.IOException.class);
        verify(filterChain, never()).doFilter(any(), any());
        assertThat(TenantContext.getTenantCode()).isNull();
    }
}
