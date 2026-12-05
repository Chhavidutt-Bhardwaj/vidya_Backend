package com.vidya.master.subscription.service;

import com.vidya.master.school.entity.School;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.school.repository.SchoolRepository;
import com.vidya.master.subscription.dto.CalculatePlanQuoteRequest;
import com.vidya.master.subscription.dto.CalculatePlanQuoteResponse;
import com.vidya.master.subscription.dto.ModuleFeatureGroupResponse;
import com.vidya.master.subscription.dto.SchoolEntitlementResponse;
import com.vidya.master.subscription.dto.SchoolFeatureOverrideRequest;
import com.vidya.master.subscription.dto.SchoolFeatureOverrideResponse;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.FeatureCategory;
import com.vidya.master.subscription.entity.FeatureStatus;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.PlanTier;
import com.vidya.master.subscription.entity.SchoolSubscription;
import com.vidya.master.subscription.entity.SchoolSubscriptionFeatureOverride;
import com.vidya.master.subscription.entity.SubscriptionFeature;
import com.vidya.master.subscription.entity.SubscriptionPlan;
import com.vidya.master.subscription.entity.SubscriptionPlanFeature;
import com.vidya.master.subscription.repository.SchoolSubscriptionFeatureOverrideRepository;
import com.vidya.master.subscription.repository.SchoolSubscriptionRepository;
import com.vidya.master.subscription.repository.SubscriptionFeatureRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("SubscriptionEntitlementService — Modular Features, Tiers, Pricing Quotes & Overrides")
class SubscriptionEntitlementServiceTest {

    @Mock
    private SchoolRepository schoolRepository;
    @Mock
    private SchoolSubscriptionRepository schoolSubscriptionRepository;
    @Mock
    private SubscriptionFeatureRepository subscriptionFeatureRepository;
    @Mock
    private SchoolSubscriptionFeatureOverrideRepository overrideRepository;

    @InjectMocks
    private SubscriptionEntitlementServiceImpl entitlementService;

    private UUID schoolId;
    private School sampleSchool;
    private SubscriptionPlan proPlan;
    private SubscriptionFeature staffAttendanceFeature;
    private SubscriptionFeature staffPayrollFeature;
    private SubscriptionFeature studentAdmissionsFeature;

    @BeforeEach
    void setUp() {
        schoolId = UUID.randomUUID();
        sampleSchool = new School("SCH-001", "Springdales Global School", null, null, null, null, "spring@vidya.io", "+919876543210", null, SchoolStatus.ACTIVE);

        proPlan = new SubscriptionPlan(
                "PRO", 1, "Professional Tier", "Standard K-12 institutional plan",
                BillingCycle.ANNUAL, new BigDecimal("49990.00"), "INR", 14,
                PlanTier.PRO, false, null, PlanStatus.ACTIVE, LocalDate.now()
        );

        staffAttendanceFeature = new SubscriptionFeature(
                "STAFF_ATTENDANCE", "Teacher & Staff Attendance", "Daily clock-in and logs",
                FeatureCategory.CORE, "STAFF_MANAGEMENT", "ATTENDANCE",
                new BigDecimal("400.00"), true, 22
        );

        staffPayrollFeature = new SubscriptionFeature(
                "STAFF_PAYROLL", "Teacher Payroll", "Salary computation and payslips",
                FeatureCategory.CORE, "STAFF_MANAGEMENT", "PAYROLL",
                new BigDecimal("1200.00"), true, 23
        );

        studentAdmissionsFeature = new SubscriptionFeature(
                "STUDENT_ADMISSIONS", "Student Admissions Wizard", "Admissions and onboarding",
                FeatureCategory.CORE, "STUDENT_MANAGEMENT", "ADMISSIONS",
                new BigDecimal("600.00"), true, 11
        );
    }

    @Test
    @DisplayName("Quote prices a plan version with an absolute discount and 18% GST (the plan price is already per cycle)")
    void shouldCalculateQuoteFromPlanVersion() {
        com.vidya.master.subscription.repository.SubscriptionPlanRepository planRepository =
                org.mockito.Mockito.mock(com.vidya.master.subscription.repository.SubscriptionPlanRepository.class);
        org.springframework.test.util.ReflectionTestUtils.setField(entitlementService, "planRepository", planRepository);
        UUID planId = UUID.randomUUID();
        when(planRepository.findById(planId)).thenReturn(Optional.of(proPlan));

        CalculatePlanQuoteRequest request = new CalculatePlanQuoteRequest(
                PlanTier.CUSTOM, BillingCycle.ANNUAL, List.of(),
                800, 50, null, planId, new BigDecimal("1000.00"), "Launch partner");

        CalculatePlanQuoteResponse quote = entitlementService.calculatePlanQuote(request);

        // student/staff counts are not priced; there are no add-ons
        assertThat(quote.tier()).isEqualTo(PlanTier.PRO);
        assertThat(quote.billingCycle()).isEqualTo(BillingCycle.ANNUAL);
        assertThat(quote.basePrice()).isEqualByComparingTo("49990.00");
        assertThat(quote.addonsTotal()).isEqualByComparingTo("0.00");
        assertThat(quote.grossAmount()).isEqualByComparingTo("49990.00");
        assertThat(quote.discountAmount()).isEqualByComparingTo("1000.00");
        assertThat(quote.taxableAmount()).isEqualByComparingTo("48990.00");
        assertThat(quote.taxRate()).isEqualByComparingTo("18.00");
        assertThat(quote.taxAmount()).isEqualByComparingTo("8818.20");
        assertThat(quote.netPayableAmount()).isEqualByComparingTo("57808.20");
        assertThat(quote.itemizedBreakdown()).hasSize(1);
    }

    @Test
    @DisplayName("Add-ons are refused by the quote: a subscription cannot carry them, so the quote would not match it")
    void quoteRefusesAddons() {
        com.vidya.master.subscription.repository.SubscriptionPlanRepository planRepository =
                org.mockito.Mockito.mock(com.vidya.master.subscription.repository.SubscriptionPlanRepository.class);
        org.springframework.test.util.ReflectionTestUtils.setField(entitlementService, "planRepository", planRepository);
        UUID planId = UUID.randomUUID();
        org.mockito.Mockito.lenient().when(planRepository.findById(planId)).thenReturn(Optional.of(proPlan));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> entitlementService.calculatePlanQuote(new CalculatePlanQuoteRequest(
                        null, BillingCycle.ANNUAL, List.of("STAFF_PAYROLL"), null, null, null, planId, null, null)))
                .isInstanceOf(com.vidya.common.exception.BusinessException.class)
                .hasMessageContaining("Add-ons cannot be quoted");
        // an empty or blank list is the same as none
        assertThat(entitlementService.calculatePlanQuote(new CalculatePlanQuoteRequest(
                null, null, java.util.Arrays.asList(" ", null), null, null, null, planId, null, null)).netPayableAmount())
                .isEqualByComparingTo("58988.20");
    }

    @Test
    @DisplayName("A tier-only quote request is refused with a clear error requiring planId")
    void tierOnlyQuoteRequiresPlan() {
        CalculatePlanQuoteRequest request = new CalculatePlanQuoteRequest(
                PlanTier.PRO, BillingCycle.ANNUAL, List.of(), 800, 50, null, null, null, null);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> entitlementService.calculatePlanQuote(request))
                .isInstanceOf(com.vidya.common.exception.BusinessException.class)
                .hasMessageContaining("planId is required");
    }

    @Test
    @DisplayName("Percentage discounts and a cycle other than the plan's are refused")
    void quoteRefusesPercentageAndOtherCycle() {
        com.vidya.master.subscription.repository.SubscriptionPlanRepository planRepository =
                org.mockito.Mockito.mock(com.vidya.master.subscription.repository.SubscriptionPlanRepository.class);
        org.springframework.test.util.ReflectionTestUtils.setField(entitlementService, "planRepository", planRepository);
        UUID planId = UUID.randomUUID();
        org.mockito.Mockito.lenient().when(planRepository.findById(planId)).thenReturn(Optional.of(proPlan));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> entitlementService.calculatePlanQuote(new CalculatePlanQuoteRequest(
                        null, null, List.of(), null, null, new BigDecimal("10"), planId, null, null)))
                .isInstanceOf(com.vidya.common.exception.BusinessException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> entitlementService.calculatePlanQuote(new CalculatePlanQuoteRequest(
                        null, BillingCycle.MONTHLY, List.of(), null, null, null, planId, null, null)))
                .isInstanceOf(com.vidya.common.exception.BusinessException.class)
                .hasMessageContaining("cycle");
    }

    @Test
    @DisplayName("Should evaluate hierarchical entitlements combining base plan and granular overrides")
    void shouldEvaluateHierarchicalEntitlements() {
        when(schoolRepository.findById(schoolId)).thenReturn(Optional.of(sampleSchool));

        SubscriptionPlanFeature pf = new SubscriptionPlanFeature(proPlan, staffAttendanceFeature, true, 100);
        proPlan.addFeature(pf);

        SchoolSubscription sub = new SchoolSubscription(
                "SUB-001", schoolId, proPlan, "PRO", 1, LocalDate.now(), LocalDate.now().plusYears(1),
                BillingCycle.ANNUAL, new BigDecimal("49990.00"), BigDecimal.ZERO, BigDecimal.ZERO,
                new BigDecimal("49990.00"), "INR", com.vidya.master.subscription.entity.SubscriptionStatus.ACTIVE,
                true, null
        );
        when(schoolSubscriptionRepository.findActiveSubscriptionsBySchoolId(schoolId))
                .thenReturn(List.of(sub));

        // School override: SuperUser specifically enabled STAFF_PAYROLL (an addon not in pro plan)
        SchoolSubscriptionFeatureOverride override = new SchoolSubscriptionFeatureOverride(
                sampleSchool, sub, "STAFF_PAYROLL", true, null, new BigDecimal("1200.00"), "Special addon", null
        );
        when(overrideRepository.findBySchoolId(schoolId)).thenReturn(List.of(override));
        when(subscriptionFeatureRepository.findAllByOrderByDisplayOrderAsc())
                .thenReturn(List.of(staffAttendanceFeature, staffPayrollFeature));

        SchoolEntitlementResponse response = entitlementService.getSchoolEntitlements(schoolId);

        assertThat(response).isNotNull();
        assertThat(response.schoolId()).isEqualTo(schoolId);
        assertThat(response.planTier()).isEqualTo(PlanTier.PRO);
        assertThat(response.modules()).isNotEmpty();

        ModuleFeatureGroupResponse staffModule = response.modules().stream()
                .filter(m -> m.moduleCode().equals("STAFF_MANAGEMENT"))
                .findFirst()
                .orElse(null);

        assertThat(staffModule).isNotNull();
        assertThat(staffModule.isModuleEnabled()).isTrue();
        assertThat(staffModule.subFeatures()).hasSize(2);
        // Both Attendance (from plan) and Payroll (from override) are enabled
        assertThat(staffModule.subFeatures().get(0).isEnabled()).isTrue();
        assertThat(staffModule.subFeatures().get(1).isEnabled()).isTrue();
    }

    @Test
    @DisplayName("Should apply SuperUser granular feature override for a school")
    void shouldApplyFeatureOverride() {
        when(schoolRepository.findById(schoolId)).thenReturn(Optional.of(sampleSchool));
        when(subscriptionFeatureRepository.findByFeatureCode("STAFF_PAYROLL"))
                .thenReturn(Optional.of(staffPayrollFeature));
        when(schoolSubscriptionRepository.findActiveSubscriptionsBySchoolId(schoolId))
                .thenReturn(Collections.emptyList());
        when(overrideRepository.findBySchoolIdAndFeatureCode(schoolId, "STAFF_PAYROLL"))
                .thenReturn(Optional.empty());

        SchoolSubscriptionFeatureOverride savedOvr = new SchoolSubscriptionFeatureOverride(
                sampleSchool, null, "STAFF_PAYROLL", true, 50, new BigDecimal("1200.00"), "SuperUser enabled payroll", null
        );
        when(overrideRepository.save(any())).thenReturn(savedOvr);

        SchoolFeatureOverrideRequest request = new SchoolFeatureOverrideRequest(
                "STAFF_PAYROLL", true, 50, new BigDecimal("1200.00"), "SuperUser enabled payroll"
        );

        SchoolFeatureOverrideResponse response = entitlementService.overrideSchoolFeature(schoolId, request, UUID.randomUUID());

        assertThat(response).isNotNull();
        assertThat(response.featureCode()).isEqualTo("STAFF_PAYROLL");
        assertThat(response.isEnabled()).isTrue();
        assertThat(response.customUsageLimit()).isEqualTo(50);
        verify(overrideRepository).save(any());
    }

    @Test
    @DisplayName("Should remove feature override and reset to plan default")
    void shouldRemoveFeatureOverride() {
        entitlementService.removeSchoolFeatureOverride(schoolId, "STAFF_PAYROLL");
        verify(overrideRepository).deleteBySchoolIdAndFeatureCode(schoolId, "STAFF_PAYROLL");
    }

    @Test
    @DisplayName("Should return true for isModuleEnabled when any sub-feature is active")
    void shouldCheckModuleLevelEnablement() {
        when(subscriptionFeatureRepository.findByParentModuleCode("STAFF_MANAGEMENT"))
                .thenReturn(List.of(staffAttendanceFeature, staffPayrollFeature));

        // Override staffAttendance to true
        SchoolSubscriptionFeatureOverride ovr = new SchoolSubscriptionFeatureOverride(
                sampleSchool, null, "STAFF_ATTENDANCE", true, null, BigDecimal.ZERO, null, null
        );
        when(subscriptionFeatureRepository.findByFeatureCode("STAFF_ATTENDANCE"))
                .thenReturn(Optional.of(staffAttendanceFeature));
        when(overrideRepository.findBySchoolIdAndFeatureCode(schoolId, "STAFF_ATTENDANCE"))
                .thenReturn(Optional.of(ovr));
        when(schoolSubscriptionRepository.findActiveSubscriptionsBySchoolId(schoolId))
                .thenReturn(List.of(subscription(com.vidya.master.subscription.entity.SubscriptionStatus.ACTIVE)));

        boolean moduleEnabled = entitlementService.isModuleEnabled(schoolId, "STAFF_MANAGEMENT");

        assertThat(moduleEnabled).isTrue();
    }

    @Test
    @DisplayName("Kill switch: an INACTIVE catalogue feature is off even with an enabling override, and is off in the tree")
    void inactiveFeatureIsOffEverywhere() {
        org.springframework.test.util.ReflectionTestUtils.setField(staffPayrollFeature, "status", FeatureStatus.INACTIVE);
        org.mockito.Mockito.lenient().when(subscriptionFeatureRepository.findByFeatureCode("STAFF_PAYROLL"))
                .thenReturn(Optional.of(staffPayrollFeature));
        SchoolSubscriptionFeatureOverride ovr = new SchoolSubscriptionFeatureOverride(
                sampleSchool, null, "STAFF_PAYROLL", true, null, BigDecimal.ZERO, null, null);
        org.mockito.Mockito.lenient().when(overrideRepository.findBySchoolIdAndFeatureCode(schoolId, "STAFF_PAYROLL"))
                .thenReturn(Optional.of(ovr));

        assertThat(entitlementService.isFeatureEnabled(schoolId, "STAFF_PAYROLL")).isFalse();

        // an override cannot switch an inactive feature on
        when(schoolRepository.findById(schoolId)).thenReturn(Optional.of(sampleSchool));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> entitlementService.overrideSchoolFeature(schoolId,
                        new SchoolFeatureOverrideRequest("STAFF_PAYROLL", true, null, null, null), UUID.randomUUID()))
                .isInstanceOf(com.vidya.common.exception.BusinessException.class)
                .hasMessageContaining("inactive");

        // entitlement tree: plan includes payroll, override enables it, but it stays off
        SubscriptionPlanFeature pf = new SubscriptionPlanFeature(proPlan, staffPayrollFeature, true, null);
        proPlan.addFeature(pf);
        SchoolSubscription sub = new SchoolSubscription(
                "SUB-002", schoolId, proPlan, "PRO", 1, LocalDate.now(), LocalDate.now().plusYears(1),
                BillingCycle.ANNUAL, new BigDecimal("49990.00"), BigDecimal.ZERO, BigDecimal.ZERO,
                new BigDecimal("49990.00"), "INR", com.vidya.master.subscription.entity.SubscriptionStatus.ACTIVE, true, null);
        when(schoolSubscriptionRepository.findActiveSubscriptionsBySchoolId(schoolId)).thenReturn(List.of(sub));
        when(overrideRepository.findBySchoolId(schoolId)).thenReturn(List.of(ovr));
        when(subscriptionFeatureRepository.findAllByOrderByDisplayOrderAsc()).thenReturn(List.of(staffPayrollFeature));

        SchoolEntitlementResponse tree = entitlementService.getSchoolEntitlements(schoolId);
        assertThat(tree.modules()).allSatisfy(m -> assertThat(m.subFeatures()).allSatisfy(f -> assertThat(f.isEnabled()).isFalse()));
    }

    private SchoolSubscription subscription(com.vidya.master.subscription.entity.SubscriptionStatus status) {
        return new SchoolSubscription(
                "SUB-S", schoolId, proPlan, "PRO", 1, LocalDate.now(), LocalDate.now().plusYears(1),
                BillingCycle.ANNUAL, new BigDecimal("49990.00"), BigDecimal.ZERO, BigDecimal.ZERO,
                new BigDecimal("49990.00"), "INR", status, true, null);
    }

    @Test
    @DisplayName("Without a TRIAL or ACTIVE subscription (e.g. SUSPENDED) nothing is granted: overrides do not bypass it")
    void overridesDoNotBypassSuspension() {
        // the plan includes attendance; payroll is enabled only by an override
        proPlan.addFeature(new SubscriptionPlanFeature(proPlan, staffAttendanceFeature, true, null));
        SchoolSubscriptionFeatureOverride payroll = new SchoolSubscriptionFeatureOverride(
                sampleSchool, null, "STAFF_PAYROLL", true, null, BigDecimal.ZERO, null, null);
        org.mockito.Mockito.lenient().when(subscriptionFeatureRepository.findByFeatureCode("STAFF_PAYROLL")).thenReturn(Optional.of(staffPayrollFeature));
        org.mockito.Mockito.lenient().when(subscriptionFeatureRepository.findByFeatureCode("STAFF_ATTENDANCE")).thenReturn(Optional.of(staffAttendanceFeature));
        org.mockito.Mockito.lenient().when(overrideRepository.findBySchoolIdAndFeatureCode(schoolId, "STAFF_PAYROLL")).thenReturn(Optional.of(payroll));
        org.mockito.Mockito.lenient().when(overrideRepository.findBySchoolIdAndFeatureCode(schoolId, "STAFF_ATTENDANCE")).thenReturn(Optional.empty());
        org.mockito.Mockito.lenient().when(overrideRepository.findBySchoolId(schoolId)).thenReturn(List.of(payroll));
        org.mockito.Mockito.lenient().when(subscriptionFeatureRepository.findByParentModuleCode("STAFF_MANAGEMENT"))
                .thenReturn(List.of(staffAttendanceFeature, staffPayrollFeature));
        org.mockito.Mockito.lenient().when(subscriptionFeatureRepository.findByStatus(FeatureStatus.ACTIVE))
                .thenReturn(List.of(staffAttendanceFeature, staffPayrollFeature));
        org.mockito.Mockito.lenient().when(subscriptionFeatureRepository.findAllByOrderByDisplayOrderAsc())
                .thenReturn(List.of(staffAttendanceFeature, staffPayrollFeature));
        org.mockito.Mockito.lenient().when(schoolRepository.findById(schoolId)).thenReturn(Optional.of(sampleSchool));

        // suspended: the TRIAL/ACTIVE query returns nothing
        when(schoolSubscriptionRepository.findActiveSubscriptionsBySchoolId(schoolId)).thenReturn(List.of());
        assertThat(entitlementService.isFeatureEnabled(schoolId, "STAFF_PAYROLL")).isFalse();
        assertThat(entitlementService.isFeatureEnabled(schoolId, "STAFF_ATTENDANCE")).isFalse();
        assertThat(entitlementService.isModuleEnabled(schoolId, "STAFF_MANAGEMENT")).isFalse();
        assertThat(entitlementService.getEnabledFeatureCodes(schoolId)).isEmpty();
        assertThat(entitlementService.getSchoolEntitlements(schoolId).modules())
                .allSatisfy(m -> assertThat(m.subFeatures()).allSatisfy(f -> assertThat(f.isEnabled()).isFalse()));

        // reactivated (ACTIVE again): plan features and the override are back
        when(schoolSubscriptionRepository.findActiveSubscriptionsBySchoolId(schoolId))
                .thenReturn(List.of(subscription(com.vidya.master.subscription.entity.SubscriptionStatus.ACTIVE)));
        assertThat(entitlementService.isFeatureEnabled(schoolId, "STAFF_PAYROLL")).isTrue();
        assertThat(entitlementService.isFeatureEnabled(schoolId, "STAFF_ATTENDANCE")).isTrue();
        assertThat(entitlementService.isModuleEnabled(schoolId, "STAFF_MANAGEMENT")).isTrue();
        assertThat(entitlementService.getEnabledFeatureCodes(schoolId))
                .containsExactlyInAnyOrder("STAFF_ATTENDANCE", "STAFF_PAYROLL", "STAFF_MANAGEMENT");
        assertThat(entitlementService.getSchoolEntitlements(schoolId).modules())
                .allSatisfy(m -> assertThat(m.subFeatures()).allSatisfy(f -> assertThat(f.isEnabled()).isTrue()));

        // the kill switch still wins over plan and override while active
        org.springframework.test.util.ReflectionTestUtils.setField(staffPayrollFeature, "status", FeatureStatus.INACTIVE);
        org.mockito.Mockito.lenient().when(subscriptionFeatureRepository.findByStatus(FeatureStatus.ACTIVE))
                .thenReturn(List.of(staffAttendanceFeature));
        assertThat(entitlementService.isFeatureEnabled(schoolId, "STAFF_PAYROLL")).isFalse();
        assertThat(entitlementService.getEnabledFeatureCodes(schoolId)).containsExactlyInAnyOrder("STAFF_ATTENDANCE", "STAFF_MANAGEMENT");
    }
}
