package com.vidya.master.community.security;

import com.vidya.master.community.controller.CommunityDetailController;
import com.vidya.master.community.dto.CommunityPersonalDetailRequest;
import com.vidya.master.community.service.CommunityDetailService;
import com.vidya.security.access.PlatformAccountRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Structural guarantees of the community detail rules ({@link CommunityAccess}) and of what
 * {@link CommunityDetailService} returns. Behaviour per role over real HTTP is covered by
 * {@code CommunityDetailSecurityWebMvcTest}.
 */
class CommunityAccessRulesTest {

    private static final SpelExpressionParser SPEL = new SpelExpressionParser();
    private static final String MEMBER = CommunityAccess.MEMBER_OF_FIRST_ARG;

    /** Internal operations: server-side callers only, never mapped to HTTP, deliberately without a rule. */
    private static final Set<String> INTERNAL = Set.of("recordLogin", "recordLogout", "recordOnboardingCommission");

    @Test
    @DisplayName("Every API-reachable service method has a parsable, permission-based, scoped rule")
    void everyServiceMethodProtected() {
        for (Method m : CommunityDetailService.class.getDeclaredMethods()) {
            if (m.isSynthetic() || Modifier.isStatic(m.getModifiers()) || !Modifier.isPublic(m.getModifiers())) {
                continue;
            }
            PreAuthorize pre = m.getAnnotation(PreAuthorize.class);
            if (INTERNAL.contains(m.getName())) {
                assertThat(pre).as(m.getName() + " is internal").isNull();
                continue;
            }
            assertThat(pre).as(m.getName() + " has @PreAuthorize").isNotNull();
            SPEL.parseExpression(pre.value());
            assertThat(pre.value()).as(m.getName() + ": permission-based, never role-based")
                    .contains("hasAuthority(").doesNotContain("hasRole(", "hasAnyRole(", "permitAll", "isAuthenticated()");
            assertThat(pre.value().contains(PlatformAccountRule.PLATFORM_ACCOUNT) || pre.value().contains(MEMBER))
                    .as(m.getName() + " is scoped to the platform or to the target community").isTrue();
            assertThat(m.getParameterTypes()[0]).as(m.getName() + ": community id is the first argument")
                    .isEqualTo(UUID.class);
            assertThat(countAuthorities(pre.value())).as(m.getName() + ": exactly one permission").isEqualTo(1);
        }
    }

    @Test
    @DisplayName("Each operation needs its own permission: read, edit and approve are never interchangeable")
    void rulesPerOperation() throws Exception {
        assertRule("getPersonalDetail", "COMMUNITY_PERSONAL_DETAILS_READ", MEMBER, UUID.class);
        assertRule("createPersonalDetail", "COMMUNITY_PERSONAL_DETAILS_EDIT", MEMBER, UUID.class,
                CommunityPersonalDetailRequest.class);
        assertRule("updatePersonalDetail", "COMMUNITY_PERSONAL_DETAILS_EDIT", MEMBER, UUID.class,
                CommunityPersonalDetailRequest.class);
        assertRule("getProfessionalDetail", "COMMUNITY_PROFESSIONAL_DETAILS_READ", MEMBER, UUID.class);
        assertRule("createProfessionalDetail", "COMMUNITY_PROFESSIONAL_DETAILS_EDIT", MEMBER, UUID.class, Map.class);
        assertRule("getAddresses", "COMMUNITY_ADDRESS_DETAILS_READ", MEMBER, UUID.class);
        assertRule("addAddress", "COMMUNITY_ADDRESS_DETAILS_EDIT", MEMBER, UUID.class, Map.class);
        assertRule("getPayrolls", "COMMUNITY_PAYROLL_READ", MEMBER, UUID.class);
        assertRule("createPayroll", "COMMUNITY_PAYROLL_EDIT", MEMBER, UUID.class, Map.class);
        assertRule("getCommissions", "COMMUNITY_COMMISSION_READ", MEMBER, UUID.class);
        assertRule("getCommissionLedger", "COMMUNITY_COMMISSION_READ", MEMBER, UUID.class, Pageable.class);
        assertRule("getLoginHistory", "COMMUNITY_LOGIN_HISTORY_READ", MEMBER, UUID.class);
        // Platform-scoped permissions (catalogue) and platform-only data (policy) need a platform account.
        assertRule("createCommission", "COMMUNITY_COMMISSION_EDIT", PlatformAccountRule.PLATFORM_ACCOUNT,
                UUID.class, Map.class);
        assertRule("getBankDetails", "COMMUNITY_BANK_DETAILS_READ", PlatformAccountRule.PLATFORM_ACCOUNT, UUID.class);
        assertRule("addBankDetail", "COMMUNITY_BANK_DETAILS_EDIT", PlatformAccountRule.PLATFORM_ACCOUNT,
                UUID.class, Map.class);
    }

    @Test
    @DisplayName("Bank rules are platform-only and never use membership; no rule uses the approve permission")
    void bankRulesPlatformOnly() throws Exception {
        for (String rule : List.of(CommunityAccess.BANK_READ, CommunityAccess.BANK_EDIT)) {
            assertThat(rule).contains(PlatformAccountRule.PLATFORM_ACCOUNT).doesNotContain(MEMBER);
        }
        for (Method m : CommunityDetailService.class.getDeclaredMethods()) {
            PreAuthorize pre = m.getAnnotation(PreAuthorize.class);
            if (pre != null) {
                assertThat(pre.value()).as(m.getName()).doesNotContain("COMMUNITY_BANK_DETAILS_APPROVE");
            }
        }
    }

    @Test
    @DisplayName("Every service method uses the named master transaction manager")
    void namedTransactionManager() {
        for (Method m : CommunityDetailService.class.getDeclaredMethods()) {
            Transactional tx = m.getAnnotation(Transactional.class);
            if (tx != null) {
                assertThat(tx.transactionManager().isEmpty() ? tx.value() : tx.transactionManager())
                        .as(m.getName()).isEqualTo("masterTransactionManager");
            }
        }
    }

    @Test
    @DisplayName("No API-reachable method returns an entity; internal methods are not mapped to HTTP")
    void dtosOnlyAndNoForgeEndpoints() {
        for (Method m : CommunityDetailService.class.getDeclaredMethods()) {
            if (!Modifier.isPublic(m.getModifiers()) || INTERNAL.contains(m.getName())) {
                continue;
            }
            assertThat(m.getGenericReturnType().getTypeName()).as(m.getName() + " returns a DTO")
                    .doesNotContain(".entity.");
        }
        for (Method m : CommunityDetailController.class.getDeclaredMethods()) {
            assertThat(m.getGenericReturnType().getTypeName()).as(m.getName()).doesNotContain(".entity.");
            PostMapping post = m.getAnnotation(PostMapping.class);
            if (post != null) {
                assertThat(Arrays.toString(post.value())).as(m.getName() + ": no client-recorded login history")
                        .doesNotContain("login-history");
            }
        }
        assertThat(CommunityDetailController.class.getAnnotation(RequestMapping.class).value())
                .containsExactly("/api/v1/communities/{communityId}/details");
    }

    @Test
    @DisplayName("Response DTOs never expose the community graph or the login session id")
    void responseShapes() {
        for (Class<?> dto : List.of(
                com.vidya.master.community.dto.CommunityPersonalDetailResponse.class,
                com.vidya.master.community.dto.CommunityProfessionalDetailResponse.class,
                com.vidya.master.community.dto.CommunityAddressResponse.class,
                com.vidya.master.community.dto.CommunityBankAccountResponse.class,
                com.vidya.master.community.dto.CommunityPayrollResponse.class,
                com.vidya.master.community.dto.CommunityCommissionResponse.class,
                com.vidya.master.community.dto.CommunityLoginHistoryResponse.class)) {
            assertThat(dto.isRecord()).as(dto.getSimpleName()).isTrue();
            for (RecordComponent c : dto.getRecordComponents()) {
                assertThat(c.getType().getName()).as(dto.getSimpleName() + "." + c.getName())
                        .doesNotContain(".entity.Community");
            }
            assertThat(Arrays.stream(dto.getRecordComponents()).map(RecordComponent::getName))
                    .as(dto.getSimpleName()).contains("communityId").doesNotContain("community", "sessionId", "version");
        }
    }

    @Test
    @DisplayName("Masking keeps only the last four characters and never echoes short values")
    void masking() {
        assertThat(SensitiveDataMasking.mask(null)).isNull();
        assertThat(SensitiveDataMasking.mask("ABCDE1234F")).isEqualTo("******234F");
        assertThat(SensitiveDataMasking.mask("123412341234")).isEqualTo("********1234");
        assertThat(SensitiveDataMasking.mask("000111222333")).isEqualTo("********2333");
        assertThat(SensitiveDataMasking.mask("1234")).isEqualTo("****");
        assertThat(SensitiveDataMasking.mask("")).isEqualTo("*");
        // A masked value can never pass the PAN/Aadhaar formats, so a round trip cannot overwrite data.
        assertThat("******234F").doesNotMatch("[A-Z]{5}[0-9]{4}[A-Z]{1}");
        assertThat("********1234").doesNotMatch("[0-9]{12}");
    }

    private static void assertRule(String method, String permission, String scope, Class<?>... params)
            throws NoSuchMethodException {
        String rule = CommunityDetailService.class.getMethod(method, params).getAnnotation(PreAuthorize.class).value();
        assertThat(rule).as(method).contains("hasAuthority('" + permission + "')", scope);
    }

    private static int countAuthorities(String rule) {
        return rule.split("hasAuthority\\(", -1).length - 1;
    }
}
