package com.vidya.master.onboarding.management;

import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.onboarding.orchestration.OnboardingOrchestrationService;
import com.vidya.master.onboarding.security.OnboardingAccess;
import com.vidya.master.onboarding.service.OnboardingService;
import com.vidya.master.provisioning.entity.TenantProvisioning;
import com.vidya.master.workflow.service.ProvisioningRunCheck;
import com.vidya.master.workflow.service.SchoolOnboardingWorkflowService;
import com.vidya.security.access.PlatformAccountRule;
import com.vidya.web.app.onboarding.OnboardingWebAccess;
import com.vidya.web.app.onboarding.OnboardingWebController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.security.access.prepost.PostAuthorize;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pure rules of Step 3.4: stage partition, action applicability, the authorization rules on every
 * onboarding service and web handler, and the provisioning run check. Behaviour against PostgreSQL with
 * database-backed principals is in {@code OnboardingManagementPostgresIntegrationTest}.
 */
class OnboardingManagementRulesTest {

    private static final SpelExpressionParser SPEL = new SpelExpressionParser();

    // ------------------------------------------------------------------ stages

    @Test
    @DisplayName("Every workflow status is in exactly one stage, so the stage cards add up to the total")
    void stagesPartitionStatuses() {
        Set<OnboardingStatus> seen = EnumSet.noneOf(OnboardingStatus.class);
        for (OnboardingStage stage : OnboardingStage.values()) {
            for (OnboardingStatus status : stage.statuses()) {
                assertThat(seen.add(status)).as(status + " in one stage only").isTrue();
                assertThat(OnboardingStage.of(status)).isEqualTo(stage);
            }
        }
        assertThat(seen).containsExactlyInAnyOrder(OnboardingStatus.values());
        assertThat(OnboardingStage.of(OnboardingStatus.PROVISIONING_FAILED)).isEqualTo(OnboardingStage.NEEDS_ATTENTION);
        assertThat(OnboardingStage.of(OnboardingStatus.VERIFICATION_PENDING)).isEqualTo(OnboardingStage.INFO_REQUESTED);
    }

    // ------------------------------------------------------------------ actions

    @Test
    @DisplayName("Actions are offered only in statuses the workflow's transition table allows")
    void actionsFollowTransitionTable() {
        for (OnboardingStatus status : OnboardingStatus.values()) {
            for (OnboardingAction action : OnboardingAction.applicable(facts(status, true, true, false, true))) {
                OnboardingStatus target = switch (action) {
                    case VERIFY -> OnboardingStatus.VERIFIED;
                    case REQUEST_INFO -> OnboardingStatus.VERIFICATION_PENDING;
                    case REJECT -> OnboardingStatus.REJECTED;
                    case SELECT_PLAN -> OnboardingStatus.PLAN_SELECTED;
                    case REQUEST_MANUAL_PAYMENT -> OnboardingStatus.PAYMENT_PENDING;
                    case CONFIRM_MANUAL_PAYMENT -> OnboardingStatus.PAYMENT_COMPLETED;
                    case WAIVE_PAYMENT -> OnboardingStatus.PAYMENT_WAIVED;
                    case APPROVE -> OnboardingStatus.APPROVED;
                    case PROVISION, RETRY_PROVISIONING -> OnboardingStatus.PROVISIONING;
                    case CREATE_ADMIN -> OnboardingStatus.PROVISIONED; // no status change
                    case ACTIVATE -> OnboardingStatus.ACTIVE;
                };
                assertThat(status.canTransitionTo(target)).as(action + " from " + status).isTrue();
            }
        }
    }

    @Test
    @DisplayName("Terminal applications offer nothing; replays (re-approve, re-reject, re-verify) are not offered")
    void noActionsOnTerminalOrRepeat() {
        for (OnboardingStatus status : List.of(OnboardingStatus.ACTIVE, OnboardingStatus.REJECTED, OnboardingStatus.CANCELLED)) {
            assertThat(OnboardingAction.applicable(facts(status, true, true, false, true))).as(status.name()).isEmpty();
        }
        assertThat(OnboardingAction.applicable(facts(OnboardingStatus.APPROVED, true, false, false, false)))
                .doesNotContain(OnboardingAction.APPROVE).contains(OnboardingAction.PROVISION);
        assertThat(OnboardingAction.applicable(facts(OnboardingStatus.VERIFIED, false, false, false, false)))
                .doesNotContain(OnboardingAction.VERIFY, OnboardingAction.REQUEST_INFO);
        assertThat(OnboardingAction.applicable(facts(OnboardingStatus.VERIFICATION_PENDING, false, false, false, false)))
                .contains(OnboardingAction.VERIFY).doesNotContain(OnboardingAction.REQUEST_INFO);
        assertThat(OnboardingAction.applicable(facts(OnboardingStatus.PAYMENT_COMPLETED, true, false, false, false)))
                .doesNotContain(OnboardingAction.CONFIRM_MANUAL_PAYMENT, OnboardingAction.WAIVE_PAYMENT);
    }

    @Test
    @DisplayName("Payment, provisioning and activation depend on server facts, not on status alone")
    void factsGateActions() {
        assertThat(OnboardingAction.applicable(facts(OnboardingStatus.PLAN_SELECTED, false, false, false, false)))
                .doesNotContain(OnboardingAction.REQUEST_MANUAL_PAYMENT);
        assertThat(OnboardingAction.applicable(facts(OnboardingStatus.PAYMENT_PENDING, true, false, false, false)))
                .doesNotContain(OnboardingAction.CONFIRM_MANUAL_PAYMENT).contains(OnboardingAction.WAIVE_PAYMENT);
        assertThat(OnboardingAction.applicable(facts(OnboardingStatus.PAYMENT_PENDING, true, true, false, false)))
                .contains(OnboardingAction.CONFIRM_MANUAL_PAYMENT).doesNotContain(OnboardingAction.SELECT_PLAN);
        assertThat(OnboardingAction.applicable(facts(OnboardingStatus.PROVISIONING, true, false, true, false)))
                .as("never a second run while one is running").isEmpty();
        assertThat(OnboardingAction.applicable(facts(OnboardingStatus.PROVISIONING, true, false, false, false)))
                .containsExactly(OnboardingAction.RETRY_PROVISIONING);
        assertThat(OnboardingAction.applicable(facts(OnboardingStatus.PROVISIONED, true, false, false, false)))
                .containsExactly(OnboardingAction.CREATE_ADMIN);
        assertThat(OnboardingAction.applicable(facts(OnboardingStatus.PROVISIONED, true, false, false, true)))
                .containsExactly(OnboardingAction.ACTIVATE);
        assertThat(OnboardingAction.applicable(facts(OnboardingStatus.PROVISIONING_FAILED, true, false, false, false)))
                .contains(OnboardingAction.RETRY_PROVISIONING).doesNotContain(OnboardingAction.REJECT);
    }

    @Test
    @DisplayName("Each action names the database permissions it needs")
    void actionPermissions() {
        assertThat(OnboardingAction.CONFIRM_MANUAL_PAYMENT.permissions()).contains("PAYMENT_MANUAL_CONFIRM");
        assertThat(OnboardingAction.WAIVE_PAYMENT.permissions()).containsExactly("ONBOARDING_PAYMENT_WAIVE");
        assertThat(OnboardingAction.ACTIVATE.permissions()).containsExactlyInAnyOrder("ONBOARDING_ACTIVATE", "TENANT_PROVISION");
        assertThat(OnboardingAction.APPROVE.permissions()).containsExactly("ONBOARDING_APPROVE");
        assertThat(OnboardingAction.REJECT.permissions()).containsExactly("ONBOARDING_APPROVE");
        assertThat(OnboardingAction.VERIFY.permissions()).containsExactly("ONBOARDING_VERIFY");
    }

    // ------------------------------------------------------------------ authorization rules

    @Test
    @DisplayName("Every onboarding service method is protected (except the internal payment event handlers)")
    void everyServiceMethodProtected() {
        for (Class<?> service : List.of(OnboardingService.class, SchoolOnboardingWorkflowService.class,
                OnboardingOrchestrationService.class, OnboardingManagementService.class)) {
            for (Method m : service.getDeclaredMethods()) {
                if (m.isSynthetic() || m.isDefault() || Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                PreAuthorize pre = m.getAnnotation(PreAuthorize.class);
                if (m.getName().equals("handlePaymentCompleted") || m.getName().equals("handlePaymentCancelled")) {
                    assertThat(pre).as("event handler is internal").isNull();
                    continue;
                }
                assertThat(pre).as(service.getSimpleName() + "." + m.getName() + " has @PreAuthorize").isNotNull();
                SPEL.parseExpression(pre.value());
                PostAuthorize post = m.getAnnotation(PostAuthorize.class);
                if (post != null) {
                    SPEL.parseExpression(post.value());
                }
                assertThat(pre.value()).as(m.getName() + ": permission-based").contains("hasAuthority(").doesNotContain("hasRole(");
                if (pre.value().contains("#p0") && !pre.value().contains("#p0.")) {
                    assertThat(m.getParameterTypes()[0]).as(m.getName() + ": application id first").isEqualTo(UUID.class);
                }
                boolean scoped = pre.value().contains(PlatformAccountRule.PLATFORM_ACCOUNT) || pre.value().contains("#p0")
                        || (post != null && post.value().contains("returnObject"));
                assertThat(scoped).as(m.getName() + " is scoped to the platform or to one application").isTrue();
            }
        }
    }

    @Test
    @DisplayName("The management service and every web handler are platform-only")
    void platformOnly() {
        for (Method m : OnboardingManagementService.class.getDeclaredMethods()) {
            assertThat(m.getAnnotation(PreAuthorize.class).value()).as(m.getName()).contains(PlatformAccountRule.PLATFORM_ACCOUNT);
        }
        int handlers = 0;
        for (Method m : OnboardingWebController.class.getDeclaredMethods()) {
            if (m.isAnnotationPresent(GetMapping.class) || m.isAnnotationPresent(PostMapping.class)) {
                handlers++;
                PreAuthorize pre = m.getAnnotation(PreAuthorize.class);
                assertThat(pre).as(m.getName()).isNotNull();
                assertThat(pre.value()).as(m.getName()).contains(PlatformAccountRule.PLATFORM_ACCOUNT);
            }
        }
        assertThat(handlers).isGreaterThanOrEqualTo(14);
        assertThat(OnboardingWebAccess.CONFIRM_PAYMENT).contains("'PAYMENT_MANUAL_CONFIRM'");
        assertThat(OnboardingWebAccess.ACTIVATE).contains("'ONBOARDING_ACTIVATE'", "'TENANT_PROVISION'");
        assertThat(OnboardingAccess.ONE_ACTIVATE).contains("'ONBOARDING_ACTIVATE'", "'TENANT_PROVISION'");
    }

    // ------------------------------------------------------------------ provisioning run check

    @Test
    @DisplayName("A provisioning attempt counts as running only while unfinished and recently changed")
    void provisioningRunCheck() {
        Instant now = Instant.now();
        TenantProvisioning record = TenantProvisioning.create(UUID.randomUUID(), "PRV-1");
        assertThat(ProvisioningRunCheck.running(now.minusSeconds(30), null, now)).as("just started, no record yet").isTrue();
        assertThat(ProvisioningRunCheck.running(now.minusSeconds(30), record, now)).isTrue();
        assertThat(ProvisioningRunCheck.running(now.minus(Duration.ofHours(2)), null, now)).as("crashed long ago").isFalse();
        record.markFailed("x");
        assertThat(ProvisioningRunCheck.running(now, record, now)).as("failed attempt is not running").isFalse();
        assertThat(ProvisioningRunCheck.running(null, null, now)).isFalse();
    }

    private static OnboardingAction.Facts facts(OnboardingStatus status, boolean subscription, boolean openManual,
                                                boolean running, boolean admin) {
        return new OnboardingAction.Facts(status, subscription, openManual, running, admin);
    }
}
