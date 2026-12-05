package com.vidya.master.subscription.service;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.master.school.entity.School;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.school.repository.SchoolRepository;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.FeatureCategory;
import com.vidya.master.subscription.entity.FeatureStatus;
import com.vidya.master.subscription.entity.PlanStatus;
import com.vidya.master.subscription.entity.PlanTier;
import com.vidya.master.subscription.entity.SchoolSubscription;
import com.vidya.master.subscription.entity.SubscriptionFeature;
import com.vidya.master.subscription.entity.SubscriptionPlan;
import com.vidya.master.subscription.entity.SubscriptionPlanFeature;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.master.subscription.management.PlatformSubscriptionManagementService;
import com.vidya.master.subscription.management.SubscriptionManagementAccess;
import com.vidya.master.subscription.mapper.SubscriptionMapper;
import com.vidya.master.subscription.repository.SchoolSubscriptionRepository;
import com.vidya.master.subscription.repository.SubscriptionPlanRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Step 3.8 rules: eligibility, pricing, state guards and access expressions (no Spring context). */
class SubscriptionRulesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 6, 15);

    private static SubscriptionPlan plan(PlanStatus status, BillingCycle cycle, String price) {
        return new SubscriptionPlan("STD", 3, "Standard", null, cycle, new BigDecimal(price), "INR", 14,
                PlanTier.PRO, false, null, status, TODAY.minusDays(10));
    }

    private static SubscriptionFeature feature(String code, String monthly) {
        return new SubscriptionFeature(code, code, null, FeatureCategory.CORE, "MOD", null, new BigDecimal(monthly), true, 1);
    }

    @Nested
    @DisplayName("Eligibility")
    class Eligibility {

        @ParameterizedTest
        @EnumSource(value = PlanStatus.class, names = {"DRAFT", "DEPRECATED", "ARCHIVED"})
        void onlyActivePlansAcceptNewSubscriptions(PlanStatus status) {
            assertThatThrownBy(() -> SubscriptionRules.requireSubscribable(plan(status, BillingCycle.MONTHLY, "100"), UUID.randomUUID(), null, TODAY))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("only ACTIVE");
            SubscriptionRules.requireSubscribable(plan(PlanStatus.ACTIVE, BillingCycle.MONTHLY, "100"), UUID.randomUUID(), null, TODAY);
        }

        @Test
        void effectiveDatesAreEnforcedInclusively() {
            SubscriptionPlan p = plan(PlanStatus.ACTIVE, BillingCycle.MONTHLY, "100");
            p.setEffectiveFrom(TODAY.plusDays(1));
            assertThatThrownBy(() -> SubscriptionRules.requireSubscribable(p, null, null, TODAY)).hasMessageContaining("not in effect");
            p.setEffectiveFrom(TODAY);
            p.setEffectiveTo(TODAY);
            SubscriptionRules.requireSubscribable(p, null, null, TODAY);
            p.setEffectiveTo(TODAY.minusDays(1));
            assertThatThrownBy(() -> SubscriptionRules.requireSubscribable(p, null, null, TODAY)).hasMessageContaining("stopped");
        }

        @Test
        void requestedCycleMustEqualThePlanCycle() {
            SubscriptionPlan p = plan(PlanStatus.ACTIVE, BillingCycle.ANNUAL, "1200");
            SubscriptionRules.requireSubscribable(p, null, BillingCycle.ANNUAL, TODAY);
            SubscriptionRules.requireSubscribable(p, null, null, TODAY);
            assertThatThrownBy(() -> SubscriptionRules.requireSubscribable(p, null, BillingCycle.MONTHLY, TODAY))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("ANNUAL");
        }

        @Test
        void customPlanOnlyForItsOwnSchool() {
            UUID owner = UUID.randomUUID();
            SubscriptionPlan p = new SubscriptionPlan("CUS", 1, "Custom", null, BillingCycle.ANNUAL, new BigDecimal("10"), "INR", 0,
                    PlanTier.CUSTOM, true, owner, PlanStatus.ACTIVE, TODAY);
            SubscriptionRules.requireSubscribable(p, owner, null, TODAY);
            assertThatThrownBy(() -> SubscriptionRules.requireSubscribable(p, UUID.randomUUID(), null, TODAY)).hasMessageContaining("another school");
            assertThatThrownBy(() -> SubscriptionRules.requireSubscribable(p, null, null, TODAY)).hasMessageContaining("another school");
            assertThatThrownBy(() -> SubscriptionRules.requireRenewable(p, UUID.randomUUID())).hasMessageContaining("another school");
        }

        @Test
        void renewalAllowsDeprecatedButNeverArchivedOrDraft() {
            SubscriptionRules.requireRenewable(plan(PlanStatus.ACTIVE, BillingCycle.MONTHLY, "1"), null);
            SubscriptionRules.requireRenewable(plan(PlanStatus.DEPRECATED, BillingCycle.MONTHLY, "1"), null);
            assertThatThrownBy(() -> SubscriptionRules.requireRenewable(plan(PlanStatus.ARCHIVED, BillingCycle.MONTHLY, "1"), null))
                    .hasMessageContaining("ARCHIVED");
            assertThatThrownBy(() -> SubscriptionRules.requireRenewable(plan(PlanStatus.DRAFT, BillingCycle.MONTHLY, "1"), null))
                    .hasMessageContaining("DRAFT");
            assertThatThrownBy(() -> SubscriptionRules.requireRenewable(plan(PlanStatus.ACTIVE, BillingCycle.ONE_TIME, "1"), null))
                    .hasMessageContaining("one-time");
        }

        @Test
        void periodEndPerCycle() {
            assertThat(SubscriptionRules.endDate(TODAY, BillingCycle.MONTHLY)).isEqualTo(TODAY.plusMonths(1));
            assertThat(SubscriptionRules.endDate(TODAY, BillingCycle.QUARTERLY)).isEqualTo(TODAY.plusMonths(3));
            assertThat(SubscriptionRules.endDate(TODAY, BillingCycle.ANNUAL)).isEqualTo(TODAY.plusYears(1));
            assertThat(SubscriptionRules.endDate(TODAY, BillingCycle.ONE_TIME)).isNull();
        }
    }

    @Nested
    @DisplayName("Pricing")
    class Pricing {

        @ParameterizedTest(name = "{0}: plan {1} + add-on 100/month x {2}")
        @CsvSource({"MONTHLY,1000.00,1", "QUARTERLY,2700.00,3", "ANNUAL,10000.00,12", "ONE_TIME,5000.00,1"})
        void planPriceIsPerCycleAndAddOnsAreMonthlyTimesMonths(BillingCycle cycle, String price, int months) {
            SubscriptionPricing.Quote q = SubscriptionPricing.price(plan(PlanStatus.ACTIVE, cycle, price), List.of(feature("ADD", "100.00")), null, null);
            BigDecimal addons = new BigDecimal("100.00").multiply(BigDecimal.valueOf(months));
            assertThat(q.planPrice()).isEqualByComparingTo(price);
            assertThat(q.addonsTotal()).isEqualByComparingTo(addons);
            assertThat(q.subtotal()).isEqualByComparingTo(new BigDecimal(price).add(addons));
            assertThat(q.tax()).isEqualByComparingTo(q.taxable().multiply(SubscriptionPricing.GST_RATE).setScale(2, java.math.RoundingMode.HALF_UP));
            assertThat(q.total()).isEqualByComparingTo(q.taxable().add(q.tax()));
            assertThat(q.taxRatePercent()).isEqualByComparingTo("18.00");
        }

        @Test
        void noVolumeOrTierMultipliers() {
            // ANNUAL is the plan's own price: no x10 multiplier, no invented tier prices
            SubscriptionPricing.Quote q = SubscriptionPricing.price(plan(PlanStatus.ACTIVE, BillingCycle.ANNUAL, "49990.00"), List.of(), null, null);
            assertThat(q.subtotal()).isEqualByComparingTo("49990.00");
            assertThat(q.tax()).isEqualByComparingTo("8998.20");
            assertThat(q.total()).isEqualByComparingTo("58988.20");
        }

        @Test
        void discountIsAbsoluteNeedsAReasonAndIsAtMostTheSubtotal() {
            SubscriptionPlan p = plan(PlanStatus.ACTIVE, BillingCycle.MONTHLY, "1000.00");
            SubscriptionPricing.Quote q = SubscriptionPricing.price(p, List.of(), new BigDecimal("250"), "Pilot school");
            assertThat(q.discount()).isEqualByComparingTo("250.00");
            assertThat(q.taxable()).isEqualByComparingTo("750.00");
            assertThat(q.tax()).isEqualByComparingTo("135.00");
            assertThat(q.total()).isEqualByComparingTo("885.00");
            assertThat(q.discountReason()).isEqualTo("Pilot school");

            SubscriptionPricing.Quote full = SubscriptionPricing.price(p, List.of(), new BigDecimal("1000"), "Free year");
            assertThat(full.total()).isEqualByComparingTo("0.00");

            assertThatThrownBy(() -> SubscriptionPricing.price(p, List.of(), new BigDecimal("250"), null)).hasMessageContaining("reason");
            assertThatThrownBy(() -> SubscriptionPricing.price(p, List.of(), new BigDecimal("250"), "  ")).hasMessageContaining("reason");
            assertThatThrownBy(() -> SubscriptionPricing.price(p, List.of(), new BigDecimal("1000.01"), "x")).isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> SubscriptionPricing.price(p, List.of(), new BigDecimal("-1"), "x")).hasMessageContaining("negative");
            assertThatThrownBy(() -> SubscriptionPricing.price(p, List.of(), new BigDecimal("1.005"), "x")).isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> SubscriptionPricing.price(p, List.of(), new BigDecimal("1"), "x".repeat(501))).isInstanceOf(BusinessException.class);
        }

        @Test
        void addOnsMustBeActiveUniqueAndNotIncluded() {
            SubscriptionPlan p = plan(PlanStatus.ACTIVE, BillingCycle.MONTHLY, "1000.00");
            SubscriptionFeature inPlan = feature("IN_PLAN", "50");
            p.addFeature(new SubscriptionPlanFeature(p, inPlan, true, null));
            assertThatThrownBy(() -> SubscriptionPricing.price(p, List.of(inPlan), null, null)).hasMessageContaining("already included");
            SubscriptionFeature off = feature("OFF", "50");
            off.setStatus(FeatureStatus.INACTIVE);
            assertThatThrownBy(() -> SubscriptionPricing.price(p, List.of(off), null, null)).hasMessageContaining("inactive");
            SubscriptionFeature twice = feature("TWICE", "50");
            assertThatThrownBy(() -> SubscriptionPricing.price(p, List.of(twice, twice), null, null)).hasMessageContaining("more than once");
        }
    }

    @Nested
    @DisplayName("State guards")
    class StateGuards {

        private final SchoolRepository schools = mock(SchoolRepository.class);
        private final SubscriptionPlanRepository plans = mock(SubscriptionPlanRepository.class);
        private final SchoolSubscriptionRepository subs = mock(SchoolSubscriptionRepository.class);
        private final SchoolSubscriptionServiceImpl service = new SchoolSubscriptionServiceImpl(schools, plans, subs, new SubscriptionMapper());

        private SchoolSubscription sub(SubscriptionStatus status) {
            SubscriptionPlan p = plan(PlanStatus.ACTIVE, BillingCycle.MONTHLY, "1000.00");
            p.setId(UUID.randomUUID());
            SchoolSubscription s = new SchoolSubscription("SUB-T", UUID.randomUUID(), p, "STD", 3, TODAY, TODAY.plusMonths(1),
                    BillingCycle.MONTHLY, new BigDecimal("1000.00"), BigDecimal.ZERO, new BigDecimal("180.00"),
                    new BigDecimal("1180.00"), "INR", status, true, null);
            s.setId(UUID.randomUUID());
            when(subs.findById(s.getId())).thenReturn(Optional.of(s));
            when(subs.save(any(SchoolSubscription.class))).thenAnswer(i -> i.getArgument(0));
            School school = new School("SCH", "School", null, null, null, null, "s@example.invalid", "+910000000000", null, SchoolStatus.ACTIVE);
            when(schools.findById(s.getSchoolId())).thenReturn(Optional.of(school));
            return s;
        }

        @ParameterizedTest
        @EnumSource(value = SubscriptionStatus.class, names = {"CANCELLED", "EXPIRED", "SUSPENDED", "ACTIVE"})
        void activateNeverRevivesClosedSubscriptions(SubscriptionStatus status) {
            SchoolSubscription s = sub(status);
            assertThatThrownBy(() -> service.activateSubscription(s.getId())).isInstanceOf(InvalidStateTransitionException.class);
            assertThat(s.getStatus()).isEqualTo(status);
            verify(subs, never()).save(any());
        }

        @ParameterizedTest
        @EnumSource(value = SubscriptionStatus.class, names = {"TRIAL", "PAYMENT_PENDING", "PAST_DUE"})
        void activateFromPendingStatuses(SubscriptionStatus status) {
            SchoolSubscription s = sub(status);
            service.activateSubscription(s.getId());
            assertThat(s.getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
        }

        @ParameterizedTest
        @EnumSource(value = SubscriptionStatus.class, names = {"TRIAL", "PAYMENT_PENDING", "SUSPENDED", "CANCELLED", "EXPIRED"})
        void suspendOnlyFromActiveOrPastDue(SubscriptionStatus status) {
            SchoolSubscription s = sub(status);
            assertThatThrownBy(() -> service.suspendSubscription(s.getId(), "r")).isInstanceOf(InvalidStateTransitionException.class);
        }

        @ParameterizedTest
        @EnumSource(value = SubscriptionStatus.class, names = {"SUSPENDED"}, mode = EnumSource.Mode.EXCLUDE)
        void reactivateOnlyFromSuspended(SubscriptionStatus status) {
            SchoolSubscription s = sub(status);
            assertThatThrownBy(() -> service.reactivateSubscription(s.getId(), null)).isInstanceOf(InvalidStateTransitionException.class);
        }

        @Test
        void suspendThenReactivateKeepsTheDates() {
            SchoolSubscription s = sub(SubscriptionStatus.ACTIVE);
            LocalDate end = s.getEndDate();
            service.suspendSubscription(s.getId(), "Non-payment");
            assertThat(s.getStatus()).isEqualTo(SubscriptionStatus.SUSPENDED);
            service.reactivateSubscription(s.getId(), null);
            assertThat(s.getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
            assertThat(s.getEndDate()).isEqualTo(end);
        }

        @ParameterizedTest
        @EnumSource(value = SubscriptionStatus.class, names = {"CANCELLED", "EXPIRED"})
        void cancelOnlyCurrent(SubscriptionStatus status) {
            SchoolSubscription s = sub(status);
            assertThatThrownBy(() -> service.cancelSubscription(s.getId(), "r")).isInstanceOf(InvalidStateTransitionException.class);
        }

        private SchoolSubscription endingOn(SubscriptionStatus status, LocalDate end) {
            SchoolSubscription s = sub(status);
            org.springframework.test.util.ReflectionTestUtils.setField(s, "endDate", end);
            return s;
        }

        @Test
        @DisplayName("A TRIAL inside the renewal window renews into a new ACTIVE period starting at its end date")
        void trialRenewsInsideTheWindow() {
            SchoolSubscription s = endingOn(SubscriptionStatus.TRIAL, LocalDate.now().plusDays(10));
            var renewed = service.renewSubscription(s.getId(), null, null);
            assertThat(s.getStatus()).isEqualTo(SubscriptionStatus.EXPIRED);
            assertThat(renewed.status()).isEqualTo(SubscriptionStatus.ACTIVE);
            assertThat(renewed.startDate()).isEqualTo(LocalDate.now().plusDays(10));
            assertThat(renewed.trialEndDate()).isNull();
            assertThat(renewed.finalAmount()).isEqualByComparingTo("1180.00");
        }

        @Test
        @DisplayName("A TRIAL outside the renewal window is refused with an explicit renewal message, not a state error")
        void trialOutsideTheWindowIsRefusedClearly() {
            SchoolSubscription s = endingOn(SubscriptionStatus.TRIAL, LocalDate.now().plusDays(60));
            assertThatThrownBy(() -> service.renewSubscription(s.getId(), null, null))
                    .isInstanceOf(BusinessException.class)
                    .isNotInstanceOf(InvalidStateTransitionException.class)
                    .hasMessageContaining("is a trial")
                    .hasMessageContaining(LocalDate.now().plusDays(30).toString());
            assertThat(s.getStatus()).isEqualTo(SubscriptionStatus.TRIAL);
            verify(subs, never()).save(any());
        }

        @ParameterizedTest
        @CsvSource({"CANCELLED,is cancelled", "SUSPENDED,reactivate it", "PAYMENT_PENDING,awaiting payment"})
        @DisplayName("Statuses that cannot renew are refused with an explicit reason")
        void nonRenewableStatusesExplainWhy(SubscriptionStatus status, String reason) {
            SchoolSubscription s = endingOn(status, LocalDate.now().plusDays(5));
            assertThatThrownBy(() -> service.renewSubscription(s.getId(), null, null))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining(reason);
            assertThat(s.getStatus()).isEqualTo(status);
        }

        @Test
        void renewalRefusalRules() {
            assertThat(SubscriptionRules.renewalRefusal("S", SubscriptionStatus.TRIAL, TODAY.plusDays(30), TODAY)).isNull();
            assertThat(SubscriptionRules.renewalRefusal("S", SubscriptionStatus.TRIAL, TODAY.plusDays(31), TODAY)).contains("is a trial");
            assertThat(SubscriptionRules.renewalRefusal("S", SubscriptionStatus.TRIAL, null, TODAY)).contains("no end date");
            assertThat(SubscriptionRules.renewalRefusal("S", SubscriptionStatus.ACTIVE, TODAY.plusDays(31), TODAY)).contains("can be renewed from");
            assertThat(SubscriptionRules.renewalRefusal("S", SubscriptionStatus.PAST_DUE, TODAY.minusDays(3), TODAY)).isNull();
            assertThat(SubscriptionRules.renewalRefusal("S", SubscriptionStatus.EXPIRED, TODAY.plusDays(300), TODAY)).isNull();
            assertThat(SubscriptionRules.RENEWABLE).containsExactlyInAnyOrder(SubscriptionStatus.TRIAL, SubscriptionStatus.ACTIVE,
                    SubscriptionStatus.PAST_DUE, SubscriptionStatus.EXPIRED);
        }

        @Test
        void onlyTrialAndActiveGrantFeatures() {
            assertThat(SubscriptionRules.ENTITLING).containsExactlyInAnyOrder(SubscriptionStatus.TRIAL, SubscriptionStatus.ACTIVE);
        }

        @Test
        void currentStatusesAreTheApprovedSet() {
            assertThat(SubscriptionRules.CURRENT).containsExactlyInAnyOrder(SubscriptionStatus.TRIAL, SubscriptionStatus.ACTIVE,
                    SubscriptionStatus.PAYMENT_PENDING, SubscriptionStatus.PAST_DUE, SubscriptionStatus.SUSPENDED);
        }
    }

    @Nested
    @DisplayName("Access rules")
    class Access {

        @Test
        void everyManagementMethodNeedsAPlatformAccount() {
            for (Method m : PlatformSubscriptionManagementService.class.getDeclaredMethods()) {
                PreAuthorize rule = m.getAnnotation(PreAuthorize.class);
                assertThat(rule).as(m.getName()).isNotNull();
                assertThat(rule.value()).as(m.getName()).contains("scope.name() == 'PLATFORM'");
                if (!List.of("overview", "subscriptions", "duplicates", "planCodes", "subscription").contains(m.getName())) {
                    assertThat(rule.value()).as(m.getName()).isEqualTo(SubscriptionManagementAccess.MANAGE);
                }
            }
            assertThat(SubscriptionManagementAccess.MANAGE).contains("hasAuthority('SUBSCRIPTION_MANAGE')");
            assertThat(SubscriptionManagementAccess.READ).contains("hasAuthority('SUBSCRIPTION_READ')");
        }

        @Test
        @DisplayName("Onboarding plan selection: a discount needs SUBSCRIPTION_MANAGE on a platform account; no discount is unchanged")
        void onboardingDiscountNeedsThePlatformManageRule() throws Exception {
            Method m = com.vidya.master.workflow.service.SchoolOnboardingWorkflowService.class.getMethod("selectPlan",
                    UUID.class, com.vidya.master.workflow.dto.PlanSelectionRequest.class);
            String rule = m.getAnnotation(PreAuthorize.class).value();
            assertThat(rule).isEqualTo(com.vidya.master.onboarding.security.OnboardingAccess.ONE_SELECT_PLAN);
            assertThat(rule).startsWith(com.vidya.master.onboarding.security.OnboardingAccess.ONE_UPDATE)
                    .contains("#p1.discountAmount.signum() == 0")
                    .contains("hasAuthority('SUBSCRIPTION_MANAGE') and " + com.vidya.security.access.PlatformAccountRule.PLATFORM_ACCOUNT);
        }

        @Test
        @DisplayName("Pricing offers no public entry point that accepts add-ons (a subscription cannot store them)")
        void pricingHasNoPublicAddonEntryPoint() {
            for (Method m : SubscriptionPricing.class.getDeclaredMethods()) {
                if (java.lang.reflect.Modifier.isPublic(m.getModifiers())) {
                    assertThat(m.getParameterTypes()).as(m.getName()).doesNotContain(List.class);
                }
            }
        }

        @Test
        void restMutationsUseTheManageRule() throws Exception {
            Class<?> c = com.vidya.master.subscription.controller.SchoolSubscriptionController.class;
            for (Method m : c.getDeclaredMethods()) {
                boolean mutation = m.isAnnotationPresent(org.springframework.web.bind.annotation.PostMapping.class)
                        || m.isAnnotationPresent(org.springframework.web.bind.annotation.PutMapping.class)
                        || m.isAnnotationPresent(org.springframework.web.bind.annotation.DeleteMapping.class);
                if (mutation) {
                    assertThat(m.getAnnotation(PreAuthorize.class).value()).as(m.getName()).isEqualTo(SubscriptionManagementAccess.MANAGE);
                }
            }
        }

        @Test
        void webChangesUseTheManageRule() {
            Class<?> c = com.vidya.web.app.subscriptions.SubscriptionWebController.class;
            for (Method m : c.getDeclaredMethods()) {
                if (m.isAnnotationPresent(org.springframework.web.bind.annotation.PostMapping.class)) {
                    assertThat(m.getAnnotation(PreAuthorize.class).value()).as(m.getName()).isEqualTo(SubscriptionManagementAccess.MANAGE);
                } else if (m.isAnnotationPresent(org.springframework.web.bind.annotation.GetMapping.class)) {
                    assertThat(m.getAnnotation(PreAuthorize.class)).as(m.getName()).isNotNull();
                }
            }
        }
    }
}
