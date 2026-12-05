package com.vidya.master.payment.management;

import com.vidya.master.payment.security.PaymentAccess;
import com.vidya.security.access.AccessScope;
import com.vidya.security.access.PlatformAccountRule;
import com.vidya.web.app.payments.PaymentWebController;
import com.vidya.web.layout.WebNavigation;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Step 3.9 Phases 1 and 2: structural rules of the platform payment pages: two GET handlers under the platform read rule
 * and exactly three POST operations, each under its own platform rule; the same rules on the query and operations
 * services; read-only query transactions; view records without internal fields; the menu entry.
 */
class PaymentManagementRulesTest {

    private static final SpelExpressionParser SPEL = new SpelExpressionParser();

    @Test
    @DisplayName("PLATFORM_READ needs PAYMENT_READ on a platform account")
    void platformReadRule() {
        SPEL.parseExpression(PaymentAccess.PLATFORM_READ);
        assertThat(PaymentAccess.PLATFORM_READ).contains("hasAuthority('PAYMENT_READ')").contains(PlatformAccountRule.PLATFORM_ACCOUNT)
                .doesNotContain("hasRole(").doesNotContain(" or ");
    }

    @Test
    @DisplayName("Operation rules: each needs its permission on a platform account; no role checks, no alternatives")
    void operationRules() {
        for (String rule : List.of(PaymentAccess.MANUAL_CONFIRM, PaymentAccess.CANCEL, PaymentAccess.PLATFORM_REFUND)) {
            SPEL.parseExpression(rule);
            assertThat(rule).contains(PlatformAccountRule.PLATFORM_ACCOUNT).doesNotContain("hasRole(").doesNotContain(" or ");
        }
        assertThat(PaymentAccess.MANUAL_CONFIRM).startsWith("hasAuthority('PAYMENT_MANUAL_CONFIRM') and ");
        assertThat(PaymentAccess.CANCEL).startsWith("hasAuthority('PAYMENT_MANUAL_CONFIRM') and ");
        assertThat(PaymentAccess.PLATFORM_REFUND).startsWith("hasAuthority('PAYMENT_REFUND') and ");
    }

    @Test
    @DisplayName("The web controller: two GET pages (PLATFORM_READ) and exactly three POST operations, each with its own rule")
    void controllerHandlers() {
        int reads = 0;
        java.util.Map<String, String> posts = new java.util.TreeMap<>();
        for (Method m : PaymentWebController.class.getDeclaredMethods()) {
            assertThat(m.isAnnotationPresent(PutMapping.class) || m.isAnnotationPresent(PatchMapping.class)
                    || m.isAnnotationPresent(DeleteMapping.class) || m.isAnnotationPresent(RequestMapping.class))
                    .as(m.getName() + " uses no other write mapping").isFalse();
            PreAuthorize pre = m.getAnnotation(PreAuthorize.class);
            if (m.isAnnotationPresent(GetMapping.class)) {
                reads++;
                assertThat(pre).as(m.getName() + " has @PreAuthorize").isNotNull();
                assertThat(pre.value()).as(m.getName()).isEqualTo(PaymentAccess.PLATFORM_READ);
            }
            if (m.isAnnotationPresent(PostMapping.class)) {
                assertThat(pre).as(m.getName() + " has @PreAuthorize").isNotNull();
                posts.put(m.getAnnotation(PostMapping.class).value()[0], pre.value());
            }
        }
        assertThat(reads).isEqualTo(2);
        assertThat(posts).containsExactly(
                java.util.Map.entry("/{id}/cancel", PaymentAccess.CANCEL),
                java.util.Map.entry("/{id}/confirm", PaymentAccess.MANUAL_CONFIRM),
                java.util.Map.entry("/{id}/refund", PaymentAccess.PLATFORM_REFUND));
        RequestMapping type = PaymentWebController.class.getAnnotation(RequestMapping.class);
        assertThat(type.method()).as("no method-specific class mapping").isEmpty();
        assertThat(type.value()).containsExactly("/app/payments");
    }

    @Test
    @DisplayName("Every query-service method is guarded by PLATFORM_READ and runs in a read-only master transaction")
    void queryServiceRules() throws Exception {
        int methods = 0;
        for (Method m : PlatformPaymentQueryService.class.getDeclaredMethods()) {
            if (m.isSynthetic() || m.isDefault() || Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            methods++;
            PreAuthorize pre = m.getAnnotation(PreAuthorize.class);
            assertThat(pre).as(m.getName() + " has @PreAuthorize").isNotNull();
            assertThat(pre.value()).as(m.getName()).isEqualTo(PaymentAccess.PLATFORM_READ);
            Method impl = PlatformPaymentQueryServiceImpl.class.getMethod(m.getName(), m.getParameterTypes());
            Transactional t = impl.getAnnotation(Transactional.class);
            assertThat(t).as(m.getName() + " is transactional").isNotNull();
            assertThat(t.readOnly()).as(m.getName() + " is read only").isTrue();
            assertThat(t.transactionManager()).isEqualTo("masterTransactionManager");
        }
        assertThat(methods).isEqualTo(3);
        // public methods of the implementation are exactly the guarded interface methods
        long implPublic = Arrays.stream(PlatformPaymentQueryServiceImpl.class.getDeclaredMethods())
                .filter(m -> Modifier.isPublic(m.getModifiers()) && !m.isSynthetic()).count();
        assertThat(implPublic).isEqualTo(methods);
    }

    @Test
    @DisplayName("Every operations-service method is guarded by its platform rule and only delegates")
    void operationsServiceRules() {
        java.util.Map<String, String> rules = new java.util.TreeMap<>();
        for (Method m : PlatformPaymentOperationsService.class.getDeclaredMethods()) {
            if (m.isSynthetic() || m.isDefault() || Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            PreAuthorize pre = m.getAnnotation(PreAuthorize.class);
            assertThat(pre).as(m.getName() + " has @PreAuthorize").isNotNull();
            rules.put(m.getName(), pre.value());
        }
        assertThat(rules).containsExactly(java.util.Map.entry("cancel", PaymentAccess.CANCEL),
                java.util.Map.entry("confirmReceived", PaymentAccess.MANUAL_CONFIRM),
                java.util.Map.entry("refundInFull", PaymentAccess.PLATFORM_REFUND));
        long implPublic = Arrays.stream(PlatformPaymentOperationsServiceImpl.class.getDeclaredMethods())
                .filter(m -> Modifier.isPublic(m.getModifiers()) && !m.isSynthetic()).count();
        assertThat(implPublic).as("no unguarded public methods").isEqualTo(rules.size());
        // the implementation holds the payment service only: rules, locks and audit stay there
        assertThat(Arrays.stream(PlatformPaymentOperationsServiceImpl.class.getDeclaredFields()).map(Field::getType).toList())
                .containsExactly(com.vidya.master.payment.service.PaymentService.class);
    }

    @Test
    @DisplayName("Sort keys map only onto sortable payment properties")
    void sortWhitelist() throws Exception {
        Field f = PaymentWebController.class.getDeclaredField("SORTS");
        f.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.Map<String, List<String>> sorts = (java.util.Map<String, List<String>>) f.get(null);
        sorts.values().forEach(props -> assertThat(PlatformPaymentQueryService.SORTABLE).containsAll(props));
        sorts.forEach((key, props) -> assertThat(props.getLast()).as(key + " ends with the tie-breaker").isEqualTo("transactionCode"));
        assertThat(PlatformPaymentQueryService.SORTABLE).doesNotContain("rawCallback", "idempotencyKey", "version");
    }

    @Test
    @DisplayName("View records carry no internal payment or audit fields")
    void viewsHaveNoInternalFields() {
        Set<String> forbidden = Set.of("rawcallback", "callback", "idempotency", "version", "notes", "signature", "secret",
                "payload", "ip", "ipaddress", "correlation", "offline");
        for (Class<?> view : PaymentManagementViews.class.getDeclaredClasses()) {
            if (!view.isRecord()) {
                continue;
            }
            for (RecordComponent c : view.getRecordComponents()) {
                String name = c.getName().toLowerCase(Locale.ROOT);
                for (String bad : forbidden) {
                    boolean hit = bad.length() <= 2 || bad.equals("version") ? name.equals(bad) : name.contains(bad);
                    assertThat(hit).as(view.getSimpleName() + "." + c.getName()).isFalse();
                }
                assertThat(c.getType().getName()).as(view.getSimpleName() + "." + c.getName() + " is not an entity")
                        .doesNotContain(".entity.PaymentTransaction").doesNotContain("java.util.Map");
            }
        }
    }

    @Test
    @DisplayName("The audit entity read by the pages is the one the payment service writes")
    void auditEntityMatches() throws Exception {
        Field f = com.vidya.master.payment.service.PaymentServiceImpl.class.getDeclaredField("AUDIT_ENTITY");
        f.setAccessible(true);
        assertThat(PlatformPaymentQueryServiceImpl.AUDIT_ENTITY).isEqualTo(f.get(null));
    }

    @Test
    @DisplayName("The Payments menu entry links to /app/payments for platform accounts with PAYMENT_READ only")
    void navigationEntry() {
        WebNavigation.Item item = new WebNavigation().all().stream().flatMap(s -> s.items().stream())
                .filter(i -> i.key().equals("payments")).findFirst().orElseThrow();
        assertThat(item.href()).isEqualTo(PaymentWebController.PATH);
        assertThat(item.permission()).isEqualTo("PAYMENT_READ");
        assertThat(item.scopes()).containsExactly(AccessScope.PLATFORM);
        assertThat(PaymentWebController.NAV_KEY).isEqualTo(item.key());
    }
}
