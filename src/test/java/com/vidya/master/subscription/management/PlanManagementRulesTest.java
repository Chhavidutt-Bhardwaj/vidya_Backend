package com.vidya.master.subscription.management;

import com.vidya.security.access.PlatformAccountRule;
import com.vidya.web.app.plans.PlanWebController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Step 3.7: every plan-management entry point is authorized with SUBSCRIPTION_MANAGE + platform account. */
class PlanManagementRulesTest {

    @Test
    @DisplayName("The rule is SUBSCRIPTION_MANAGE plus a platform account; the school-scoped SUBSCRIPTION_READ is not accepted")
    void rule() {
        assertThat(PlanManagementAccess.MANAGE)
                .isEqualTo("hasAuthority('SUBSCRIPTION_MANAGE') and " + PlatformAccountRule.PLATFORM_ACCOUNT)
                .doesNotContain("SUBSCRIPTION_READ");
    }

    @Test
    @DisplayName("Every service method declares the rule")
    void everyServiceMethod() {
        Method[] methods = PlatformPlanManagementService.class.getDeclaredMethods();
        assertThat(methods).isNotEmpty();
        for (Method m : methods) {
            PreAuthorize pa = m.getAnnotation(PreAuthorize.class);
            assertThat(pa).as(m.getName()).isNotNull();
            assertThat(pa.value()).as(m.getName()).isEqualTo(PlanManagementAccess.MANAGE);
        }
    }

    @Test
    @DisplayName("Every page handler declares the rule")
    void everyPageHandler() {
        List<Method> handlers = Arrays.stream(PlanWebController.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(GetMapping.class) || m.isAnnotationPresent(PostMapping.class))
                .toList();
        assertThat(handlers).hasSizeGreaterThanOrEqualTo(11);
        for (Method m : handlers) {
            PreAuthorize pa = m.getAnnotation(PreAuthorize.class);
            assertThat(pa).as(m.getName()).isNotNull();
            assertThat(pa.value()).as(m.getName()).isEqualTo(PlanManagementAccess.MANAGE);
        }
    }
}
