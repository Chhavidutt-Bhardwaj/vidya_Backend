package com.vidya.security.accessmanagement;

import com.vidya.security.access.PlatformAccountRule;
import com.vidya.security.access.CriticalPermissions;
import com.vidya.security.access.controller.AccessControlAdminController;
import com.vidya.web.app.access.AccessWebController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Step 3.6: static guarantees of the Access Management authorization wiring. */
class AccessManagementRulesTest {

    @Test
    @DisplayName("Critical permissions are exactly the four approved codes")
    void criticalPermissions() {
        assertThat(CriticalPermissions.CODES).containsExactlyInAnyOrder("ACCESS_CONTROL_READ", "ACCESS_CONTROL_MANAGE",
                "USER_READ", "USER_UPDATE");
        assertThat(CriticalPermissions.isCritical("SCHOOL_READ")).isFalse();
        assertThat(CriticalPermissions.isCritical(null)).isFalse();
    }

    @Test
    @DisplayName("Every service method requires a platform account and an access-control permission")
    void serviceMethodsAuthorized() {
        for (Method m : PlatformAccessManagementService.class.getDeclaredMethods()) {
            PreAuthorize p = m.getAnnotation(PreAuthorize.class);
            assertThat(p).as(m.getName()).isNotNull();
            assertThat(p.value()).as(m.getName()).contains(PlatformAccountRule.PLATFORM_ACCOUNT).contains("ACCESS_CONTROL_");
            if (!m.getName().startsWith("api") || m.getName().startsWith("apiList") || m.getName().startsWith("apiGet")
                    || m.getName().equals("apiEffectiveAccess")) {
                continue;
            }
            assertThat(p.value()).as(m.getName()).contains("ACCESS_CONTROL_MANAGE");
        }
    }

    @Test
    @DisplayName("Every REST and page handler requires a platform account")
    void handlersAuthorized() {
        for (Class<?> c : List.of(AccessControlAdminController.class, AccessWebController.class)) {
            List<Method> handlers = Arrays.stream(c.getDeclaredMethods())
                    .filter(m -> Modifier.isPublic(m.getModifiers()))
                    .filter(m -> Arrays.stream(m.getAnnotations()).anyMatch(a ->
                            a.annotationType().isAnnotationPresent(RequestMapping.class)))
                    .toList();
            assertThat(handlers).as(c.getSimpleName()).isNotEmpty();
            for (Method m : handlers) {
                PreAuthorize p = m.getAnnotation(PreAuthorize.class);
                assertThat(p).as(c.getSimpleName() + "." + m.getName()).isNotNull();
                assertThat(p.value()).as(c.getSimpleName() + "." + m.getName()).contains(PlatformAccountRule.PLATFORM_ACCOUNT);
            }
        }
    }

    @Test
    @DisplayName("Pages can only create platform or community roles")
    void creatableScopes() {
        assertThat(Set.copyOf(AccessManagementViews.CREATABLE_ROLE_SCOPES)).extracting(Enum::name)
                .containsExactlyInAnyOrder("PLATFORM", "COMMUNITY");
    }
}
