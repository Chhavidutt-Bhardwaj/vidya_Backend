package com.vidya.master.workflow.service;

import com.vidya.master.workflow.admin.dto.InitialSchoolAdminRequest;
import com.vidya.master.workflow.admin.dto.InitialSchoolAdminResponse;
import com.vidya.master.workflow.dto.PlanSelectionRequest;
import com.vidya.master.workflow.dto.PlanSelectionResponse;
import com.vidya.master.workflow.dto.SchoolOnboardingProgressResponse;
import com.vidya.master.workflow.dto.WorkflowActivationResponse;
import com.vidya.master.workflow.dto.WorkflowActivateRequest;
import com.vidya.master.workflow.dto.WorkflowApprovalResponse;
import com.vidya.master.workflow.dto.WorkflowApproveRequest;
import com.vidya.master.workflow.dto.WorkflowPaymentInitiateRequest;
import com.vidya.master.workflow.dto.WorkflowPaymentInitiateResponse;
import com.vidya.master.workflow.dto.WorkflowProvisionRequest;
import com.vidya.master.workflow.dto.WorkflowProvisionResponse;
import com.vidya.master.workflow.dto.WorkflowRetryRequest;
import com.vidya.master.workflow.event.PaymentCompletedEvent;

import com.vidya.master.onboarding.security.OnboardingAccess;
import org.springframework.security.access.prepost.PreAuthorize;

import java.util.UUID;

/**
 * Core application orchestration service coordinating the end-to-end School Onboarding Pipeline:
 * Onboarding -> Verification -> Plan Selection -> Subscription Snapshot -> Payment -> Approval ->
 * Tenant DB Provisioning -> Flyway Migration -> Tenant Initialization -> School Admin -> School Activation.
 *
 * <p>Every action is authorized here ({@link OnboardingAccess}) with the rules the REST API applies at its
 * controllers. {@link #handlePaymentCompleted} and {@link #handlePaymentCancelled} are the exceptions: they are internal
 * event handlers invoked by the payment service after that caller's own authorization.
 */
public interface SchoolOnboardingWorkflowService {

    /** A discount needs {@code SUBSCRIPTION_MANAGE} on a platform account (see {@link OnboardingAccess#ONE_SELECT_PLAN}). */
    @PreAuthorize(OnboardingAccess.ONE_SELECT_PLAN)
    PlanSelectionResponse selectPlan(UUID onboardingId, PlanSelectionRequest request);

    @PreAuthorize(OnboardingAccess.ONE_UPDATE)
    WorkflowPaymentInitiateResponse initiatePayment(UUID onboardingId, WorkflowPaymentInitiateRequest request);

    void handlePaymentCompleted(PaymentCompletedEvent event);

    /**
     * Internal event handler (like {@link #handlePaymentCompleted}): when platform staff cancel the last open payment of
     * an application awaiting payment, the application returns to PLAN_SELECTED with its subscription unchanged, so a
     * new payment can be requested.
     */
    void handlePaymentCancelled(com.vidya.master.workflow.event.PaymentCancelledEvent event);

    @PreAuthorize(OnboardingAccess.ONE_APPROVE)
    WorkflowApprovalResponse approveOnboarding(UUID onboardingId, WorkflowApproveRequest request);

    /**
     * Explicitly waives the onboarding payment. Requires {@code ONBOARDING_PAYMENT_WAIVE}; the
     * approver recorded in the audit trail is the authenticated user.
     */
    @PreAuthorize(OnboardingAccess.ONE_WAIVE)
    com.vidya.master.workflow.dto.PaymentWaiverResponse waivePayment(
            UUID onboardingId, com.vidya.master.workflow.dto.PaymentWaiverRequest request);

    @PreAuthorize(OnboardingAccess.ONE_PROVISION)
    WorkflowProvisionResponse provisionTenant(UUID onboardingId, WorkflowProvisionRequest request);

    @PreAuthorize(OnboardingAccess.ONE_ADMIN_CREATE)
    InitialSchoolAdminResponse createInitialAdmin(UUID onboardingId, InitialSchoolAdminRequest request);

    @PreAuthorize(OnboardingAccess.ONE_ACTIVATE)
    WorkflowActivationResponse activateSchool(UUID onboardingId, WorkflowActivateRequest request);

    @PreAuthorize(OnboardingAccess.ONE_ACTIVATE)
    WorkflowActivationResponse retryWorkflow(UUID onboardingId, WorkflowRetryRequest request);

    @PreAuthorize(OnboardingAccess.ONE_READ)
    SchoolOnboardingProgressResponse getWorkflowProgress(UUID onboardingId);
}
