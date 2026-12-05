package com.vidya.master.school.security;

import com.vidya.master.school.service.SchoolDetailService;
import com.vidya.master.school.service.SchoolService;
import com.vidya.security.access.PlatformAccountRule;
import com.vidya.web.app.school.SchoolWebAccess;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.security.access.prepost.PostAuthorize;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Structural guarantees of the service-level school rules ({@link SchoolAccess}). Behaviour with real,
 * database-backed principals is covered by {@code SchoolManagementPostgresIntegrationTest}.
 */
class SchoolAccessRulesTest {

    private static final SpelExpressionParser SPEL = new SpelExpressionParser();

    @Test
    @DisplayName("Every SchoolService and SchoolDetailService method is protected by a parsable rule")
    void everyServiceMethodProtected() {
        for (Class<?> service : List.of(SchoolService.class, SchoolDetailService.class)) {
            for (Method m : service.getDeclaredMethods()) {
                if (m.isSynthetic() || m.isDefault() || java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                PreAuthorize pre = m.getAnnotation(PreAuthorize.class);
                assertThat(pre).as(service.getSimpleName() + "." + m.getName() + " has @PreAuthorize").isNotNull();
                SPEL.parseExpression(pre.value()); // throws on a syntax error
                PostAuthorize post = m.getAnnotation(PostAuthorize.class);
                if (post != null) {
                    SPEL.parseExpression(post.value());
                }
                assertThat(pre.value()).as(m.getName() + ": permission-based, never role-based")
                        .contains("hasAuthority(").doesNotContain("hasRole(");
                if (pre.value().contains("#p0")) {
                    assertThat(m.getParameterTypes()).as(m.getName() + ": school id is the first argument")
                            .isNotEmpty();
                    assertThat(m.getParameterTypes()[0]).as(m.getName()).isEqualTo(UUID.class);
                }
                // Every rule is scoped: either platform-only, or to the school in the first argument.
                assertThat(pre.value().contains(PlatformAccountRule.PLATFORM_ACCOUNT) || pre.value().contains("#p0")
                        || (post != null && post.value().contains("returnObject")))
                        .as(m.getName() + " is scoped to the platform or to one school").isTrue();
            }
        }
    }

    @Test
    @DisplayName("Status changes need SCHOOL_UPDATE + TENANT_SUSPEND on a platform account; verification ONBOARDING_VERIFY")
    void sensitiveRules() throws Exception {
        assertThat(rule(SchoolService.class, "changeSchoolStatus", UUID.class,
                com.vidya.master.school.entity.SchoolStatus.class, String.class))
                .contains("'SCHOOL_UPDATE'", "'TENANT_SUSPEND'", PlatformAccountRule.PLATFORM_ACCOUNT);
        assertThat(rule(SchoolService.class, "createSchool", com.vidya.master.school.dto.CreateSchoolRequest.class))
                .contains("'SCHOOL_CREATE'", PlatformAccountRule.PLATFORM_ACCOUNT);
        assertThat(rule(SchoolDetailService.class, "verifyDocument", UUID.class, UUID.class, UUID.class))
                .contains("'ONBOARDING_VERIFY'", PlatformAccountRule.PLATFORM_ACCOUNT, "#p2 == principal.userId");
        assertThat(rule(SchoolDetailService.class, "rejectDocument", UUID.class, UUID.class, UUID.class, String.class))
                .contains("'ONBOARDING_VERIFY'", PlatformAccountRule.PLATFORM_ACCOUNT, "#p2 == principal.userId");
    }

    @Test
    @DisplayName("Web page rules are the platform-only service rules (one definition, no drift)")
    void webRulesReuseServiceRules() {
        assertThat(SchoolWebAccess.READ).isEqualTo(SchoolAccess.READ_ALL);
        assertThat(SchoolWebAccess.UPDATE).isEqualTo(SchoolAccess.UPDATE_ANY);
        assertThat(SchoolWebAccess.STATUS).isEqualTo(SchoolAccess.CHANGE_STATUS);
        assertThat(SchoolWebAccess.VERIFY).isEqualTo(SchoolAccess.VERIFY_DOCUMENTS);
        for (String rule : List.of(SchoolWebAccess.READ, SchoolWebAccess.UPDATE, SchoolWebAccess.STATUS, SchoolWebAccess.VERIFY)) {
            assertThat(rule).contains(PlatformAccountRule.PLATFORM_ACCOUNT);
        }
    }

    private static String rule(Class<?> type, String name, Class<?>... params) throws NoSuchMethodException {
        return type.getMethod(name, params).getAnnotation(PreAuthorize.class).value();
    }
}
