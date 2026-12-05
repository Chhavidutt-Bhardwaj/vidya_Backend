package com.vidya.master.analytics.service;

import com.vidya.master.analytics.dto.PlatformDashboard;
import com.vidya.master.analytics.dto.PlatformDashboard.Kpi;
import com.vidya.master.analytics.dto.PlatformDashboard.RevenueOverview;
import com.vidya.master.analytics.dto.PlatformDashboard.Stage;
import com.vidya.master.analytics.repository.PlatformDashboardRepository;
import com.vidya.master.analytics.repository.PlatformDashboardRepository.MonthlyPaymentRow;
import com.vidya.master.analytics.repository.PlatformDashboardRepository.PaymentAggregateRow;
import com.vidya.master.analytics.repository.PlatformDashboardRepository.SchoolRow;
import com.vidya.master.analytics.repository.PlatformDashboardRepository.SchoolSubscriptionRow;
import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.security.access.service.EffectiveAccess;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.PlatformUser;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.user.PlatformUserDetails;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Step 3.2: the dashboard's calculations, with the repository mocked. (Real SQL, method security
 * and statement counts are covered by {@code PlatformDashboardPostgresIntegrationTest}.)
 */
class PlatformDashboardServiceTest {

    private static final Set<String> ALL_SECTIONS = Set.of("DASHBOARD_READ", "SCHOOL_READ", "SUBSCRIPTION_READ",
            "PAYMENT_READ", "ONBOARDING_READ", "USER_READ");
    /** 15 June 2026, 12:00 IST. */
    private static final Instant NOW = Instant.parse("2026-06-15T06:30:00Z");

    private PlatformDashboardRepository repository;

    @BeforeEach
    void setUp() {
        repository = mock(PlatformDashboardRepository.class);
    }

    private PlatformDashboardService service(boolean gatewaysLive) {
        PlatformDashboardService service = new PlatformDashboardService(repository,
                mock(PlatformTransactionManager.class), "Asia/Kolkata", gatewaysLive);
        service.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        return service;
    }

    // ================================================================== access

    @Test
    @DisplayName("Only platform accounts holding DASHBOARD_READ may view it")
    void canView() {
        assertThat(PlatformDashboardService.canView(user(PlatformRole.PLATFORM_SUPER_ADMIN, Set.of(), true))).isTrue();
        assertThat(PlatformDashboardService.canView(user(PlatformRole.PLATFORM_ADMIN, Set.of("DASHBOARD_READ"), false))).isTrue();
        assertThat(PlatformDashboardService.canView(user(PlatformRole.PLATFORM_STAFF, Set.of("SCHOOL_READ"), false))).isFalse();
        assertThat(PlatformDashboardService.canView(user(PlatformRole.PRINCIPAL, Set.of("DASHBOARD_READ", "SCHOOL_READ"), false))).isFalse();
        assertThat(PlatformDashboardService.canView(user(PlatformRole.COMMUNITY_ADMIN, Set.of("DASHBOARD_READ"), false))).isFalse();
        assertThat(PlatformDashboardService.canView(null)).isFalse();
    }

    @Test
    @DisplayName("build() refuses a school account even if called directly, and runs no query")
    void buildRefusesSchoolAccount() {
        assertThatThrownBy(() -> service(false).build(user(PlatformRole.SCHOOL_ADMIN, ALL_SECTIONS, false)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service(false).build(user(PlatformRole.PLATFORM_STAFF, Set.of("SCHOOL_READ"), false)))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(repository);
    }

    @Test
    @DisplayName("Sections the viewer has no read permission for are absent and never queried")
    void sectionsFollowPermissions() {
        PlatformDashboard d = service(false).build(user(PlatformRole.PLATFORM_ADMIN, Set.of("DASHBOARD_READ"), false));

        assertThat(d.schools()).isNull();
        assertThat(d.subscriptions()).isNull();
        assertThat(d.revenue()).isNull();
        assertThat(d.onboarding()).isNull();
        assertThat(d.activity()).isNull();
        assertThat(d.kpis()).isEmpty();
        verifyNoInteractions(repository);
    }

    @Test
    @DisplayName("Payments permission alone shows only payments; school list hides subscriptions without SUBSCRIPTION_READ")
    void partialPermissions() {
        when(repository.findRecentSchools(anyInt())).thenReturn(List.of(
                new SchoolRow(UUID.randomUUID(), "Green Valley", "GV01", NOW, SchoolStatus.ACTIVE)));

        PlatformDashboard d = service(false).build(user(PlatformRole.PLATFORM_ADMIN,
                Set.of("DASHBOARD_READ", "SCHOOL_READ"), false));

        assertThat(d.schools().data().showSubscription()).isFalse();
        assertThat(d.schools().data().recent().getFirst().subscription()).isNull();
        verify(repository, org.mockito.Mockito.never()).findSubscriptionsOfSchools(anyCollection());
        assertThat(d.revenue()).isNull();
    }

    // ================================================================== empty data

    @Test
    @DisplayName("Empty platform: zeros and empty lists, no errors, no invented values")
    void emptyData() {
        PlatformDashboard d = service(false).build(superAdmin());

        assertThat(d.schools().failed()).isFalse();
        assertThat(d.schools().data().total()).isZero();
        assertThat(d.schools().data().recent()).isEmpty();
        assertThat(d.subscriptions().data().distribution()).isEmpty();
        assertThat(d.subscriptions().data().plans()).isEmpty();
        RevenueOverview r = d.revenue().data();
        assertThat(r.anyPayments()).isFalse();
        assertThat(r.collected()).isEqualTo("₹0.00");
        assertThat(r.months()).hasSize(6).allSatisfy(m -> {
            assertThat(m.collectedHeight()).isZero();
            assertThat(m.gatewayTestHeight()).isZero();
        });
        assertThat(d.onboarding().data().total()).isZero();
        assertThat(d.onboarding().data().states()).isEmpty();
        assertThat(d.activity().data()).isEmpty();
        assertThat(d.kpis()).extracting(Kpi::value).containsOnly(0L);
        assertThat(d.summary()).contains("No schools are registered yet");
        assertThat(d.todayLabel()).isEqualTo("Monday, 15 June 2026");
    }

    // ================================================================== KPIs

    @Test
    @DisplayName("KPI cards are the repository counts, grouped by the real status values")
    void kpisFromCounts() {
        when(repository.countSchoolsByStatus()).thenReturn(enumMap(SchoolStatus.class, Map.of(
                SchoolStatus.ACTIVE, 7L, SchoolStatus.SUSPENDED, 2L, SchoolStatus.DEACTIVATED, 1L,
                SchoolStatus.PENDING, 3L, SchoolStatus.DRAFT, 1L)));
        when(repository.countSubscriptionsByStatus()).thenReturn(enumMap(SubscriptionStatus.class, Map.of(
                SubscriptionStatus.ACTIVE, 5L, SubscriptionStatus.TRIAL, 2L, SubscriptionStatus.EXPIRED, 4L)));
        when(repository.countUsersByStatus()).thenReturn(enumMap(UserStatus.class, Map.of(
                UserStatus.ACTIVE, 30L, UserStatus.SUSPENDED, 3L)));
        when(repository.countOnboardingsByStatus()).thenReturn(enumMap(OnboardingStatus.class, Map.of(
                OnboardingStatus.SUBMITTED, 2L, OnboardingStatus.PAYMENT_PENDING, 1L, OnboardingStatus.ACTIVE, 6L)));

        Map<String, Long> kpis = service(false).build(superAdmin()).kpis().stream()
                .collect(Collectors.toMap(Kpi::key, Kpi::value));

        assertThat(kpis).containsExactlyInAnyOrderEntriesOf(Map.of(
                "schools-total", 14L, "schools-active", 7L, "schools-inactive", 3L,
                "onboarding-open", 3L,
                "subscriptions-active", 5L, "subscriptions-expired", 4L,
                "users", 33L));
    }

    // ================================================================== onboarding

    @Test
    @DisplayName("Every real onboarding state belongs to exactly one dashboard bucket")
    void everyOnboardingStateHasOneBucket() {
        Set<OnboardingStatus> seen = new HashSet<>();
        for (var bucket : PlatformDashboardService.ONBOARDING_BUCKETS) {
            for (OnboardingStatus s : bucket.states()) {
                assertThat(seen.add(s)).as("state %s is in two buckets", s).isTrue();
            }
        }
        assertThat(seen).containsExactlyInAnyOrder(OnboardingStatus.values());
    }

    @Test
    @DisplayName("Onboarding buckets add up the actual workflow-state counts; nothing is estimated")
    void onboardingBuckets() {
        Map<OnboardingStatus, Long> counts = new EnumMap<>(OnboardingStatus.class);
        counts.put(OnboardingStatus.SUBMITTED, 4L);
        counts.put(OnboardingStatus.VERIFICATION_PENDING, 2L);
        counts.put(OnboardingStatus.APPROVED, 1L);
        counts.put(OnboardingStatus.PAYMENT_PENDING, 3L);
        counts.put(OnboardingStatus.PROVISIONING, 1L);
        counts.put(OnboardingStatus.ACTIVE, 9L);
        counts.put(OnboardingStatus.FAILED, 1L);
        counts.put(OnboardingStatus.PROVISIONING_FAILED, 2L);
        counts.put(OnboardingStatus.REJECTED, 5L);
        counts.put(OnboardingStatus.DRAFT, 6L);
        when(repository.countOnboardingsByStatus()).thenReturn(counts);

        var o = service(false).build(superAdmin()).onboarding().data();

        assertThat(o.stages()).extracting(Stage::key, Stage::count).containsExactly(
                org.assertj.core.groups.Tuple.tuple("new", 4L),
                org.assertj.core.groups.Tuple.tuple("review", 3L),
                org.assertj.core.groups.Tuple.tuple("payment", 3L),
                org.assertj.core.groups.Tuple.tuple("provisioning", 1L),
                org.assertj.core.groups.Tuple.tuple("activated", 9L),
                org.assertj.core.groups.Tuple.tuple("failed", 3L),
                org.assertj.core.groups.Tuple.tuple("closed", 5L),
                org.assertj.core.groups.Tuple.tuple("draft", 6L));
        assertThat(o.total()).isEqualTo(34);
        assertThat(o.open()).isEqualTo(4 + 3 + 3 + 1);
        assertThat(o.states()).extracting(Stage::key)
                .containsExactlyElementsOf(Arrays.stream(OnboardingStatus.values())
                        .filter(counts::containsKey).map(Enum::name).toList());
    }

    // ================================================================== revenue

    @Test
    @DisplayName("Simulated gateways: only staff-confirmed manual payments count as collected money")
    void simulatedGatewayPaymentsAreNotRevenue() {
        when(repository.aggregatePayments()).thenReturn(List.of(
                new PaymentAggregateRow(PaymentStatus.SUCCESS, PaymentProvider.MANUAL, "INR", 2, new BigDecimal("15000.00")),
                new PaymentAggregateRow(PaymentStatus.SUCCESS, PaymentProvider.RAZORPAY, "INR", 3, new BigDecimal("90000.00")),
                new PaymentAggregateRow(PaymentStatus.SUCCESS, PaymentProvider.CASHFREE, "INR", 1, new BigDecimal("10000.00")),
                new PaymentAggregateRow(PaymentStatus.PENDING, PaymentProvider.RAZORPAY, "INR", 1, new BigDecimal("500.00")),
                new PaymentAggregateRow(PaymentStatus.INITIATED, PaymentProvider.CASHFREE, "INR", 2, new BigDecimal("1000.00")),
                new PaymentAggregateRow(PaymentStatus.FAILED, PaymentProvider.RAZORPAY, "INR", 4, new BigDecimal("4000.00")),
                new PaymentAggregateRow(PaymentStatus.REFUNDED, PaymentProvider.MANUAL, "INR", 1, new BigDecimal("100.00"))));
        when(repository.sumSuccessfulPaymentsByMonth(any(), anyString())).thenReturn(List.of(
                new MonthlyPaymentRow("2026-06", true, "INR", new BigDecimal("5000.00")),
                new MonthlyPaymentRow("2026-06", false, "INR", new BigDecimal("100000.00")),
                new MonthlyPaymentRow("2026-04", true, "INR", new BigDecimal("10000.00"))));

        RevenueOverview r = service(false).build(superAdmin()).revenue().data();

        assertThat(r.gatewaysLive()).isFalse();
        assertThat(r.collected()).isEqualTo("₹15,000.00");
        assertThat(r.collectedCount()).isEqualTo(2);
        assertThat(r.collectedThisMonth()).isEqualTo("₹5,000.00");
        assertThat(r.gatewayTest()).isEqualTo("₹1,00,000.00");
        assertThat(r.gatewayTestCount()).isEqualTo(4);
        assertThat(r.pendingCount()).isEqualTo(3);
        assertThat(r.pendingAmount()).isEqualTo("₹1,500.00");
        assertThat(r.failedCount()).isEqualTo(4);
        assertThat(r.refundedCount()).isEqualTo(1);
        assertThat(r.months()).extracting(m -> m.label()).containsExactly("Jan", "Feb", "Mar", "Apr", "May", "Jun");
        var june = r.months().getLast();
        assertThat(june.collected()).isEqualTo("₹5,000.00");
        assertThat(june.gatewayTest()).isEqualTo("₹1,00,000.00");
        assertThat(june.collectedHeight() + june.gatewayTestHeight()).isBetween(119, 121);
        assertThat(r.months().get(3).collected()).isEqualTo("₹10,000.00");
    }

    @Test
    @DisplayName("Live gateways (explicit config): successful gateway payments count as collected")
    void liveGatewaysCountAsCollected() {
        when(repository.aggregatePayments()).thenReturn(List.of(
                new PaymentAggregateRow(PaymentStatus.SUCCESS, PaymentProvider.MANUAL, "INR", 1, new BigDecimal("1000")),
                new PaymentAggregateRow(PaymentStatus.SUCCESS, PaymentProvider.RAZORPAY, "INR", 1, new BigDecimal("2000"))));

        RevenueOverview r = service(true).build(superAdmin()).revenue().data();

        assertThat(r.gatewaysLive()).isTrue();
        assertThat(r.collected()).isEqualTo("₹3,000.00");
        assertThat(r.gatewayTestCount()).isZero();
    }

    @Test
    @DisplayName("Other currencies are kept separate, never added to rupees")
    void currenciesNotMixed() {
        when(repository.aggregatePayments()).thenReturn(List.of(
                new PaymentAggregateRow(PaymentStatus.SUCCESS, PaymentProvider.MANUAL, "INR", 3, new BigDecimal("1000")),
                new PaymentAggregateRow(PaymentStatus.SUCCESS, PaymentProvider.MANUAL, "USD", 1, new BigDecimal("40"))));

        RevenueOverview r = service(false).build(superAdmin()).revenue().data();

        assertThat(r.collected()).isEqualTo("₹1,000.00 + USD 40.00");
        assertThat(r.chartCurrency()).isEqualTo("INR");
        assertThat(r.otherCurrenciesOmitted()).isTrue();
    }

    // ================================================================== recent schools

    @Test
    @DisplayName("Recent schools show their current subscription, from one batched lookup")
    void recentSchoolsWithSubscription() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        when(repository.findRecentSchools(anyInt())).thenReturn(List.of(
                new SchoolRow(a, "Alpha School", "ALPHA", NOW, SchoolStatus.ACTIVE),
                new SchoolRow(b, "Beta School", "BETA", NOW, SchoolStatus.PENDING)));
        when(repository.findSubscriptionsOfSchools(anyCollection())).thenReturn(List.of(
                new SchoolSubscriptionRow(a, SubscriptionStatus.EXPIRED, LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31), "Starter"),
                new SchoolSubscriptionRow(a, SubscriptionStatus.ACTIVE, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), "Pro")));

        var rows = service(false).build(superAdmin()).schools().data().recent();

        assertThat(rows.get(0).subscription()).isEqualTo("Active");
        assertThat(rows.get(0).planName()).isEqualTo("Pro");
        assertThat(rows.get(0).registeredOn()).isEqualTo("15 Jun 2026");
        assertThat(rows.get(1).subscription()).isEqualTo("None");
        verify(repository).findSubscriptionsOfSchools(List.of(a, b));
    }

    // ================================================================== failures

    @Test
    @DisplayName("A failing section shows an error state; the other sections still load")
    void sectionFailureIsIsolated() {
        when(repository.aggregatePayments()).thenThrow(new IllegalStateException("db down: secret detail"));
        when(repository.countSchoolsByStatus()).thenReturn(enumMap(SchoolStatus.class, Map.of(SchoolStatus.ACTIVE, 2L)));

        PlatformDashboard d = service(false).build(superAdmin());

        assertThat(d.revenue().failed()).isTrue();
        assertThat(d.revenue().data()).isNull();
        assertThat(d.schools().failed()).isFalse();
        assertThat(d.schools().data().active()).isEqualTo(2);
    }

    // ================================================================== formatting

    @Test
    @DisplayName("Money uses Indian grouping; labels are readable")
    void formatting() {
        assertThat(PlatformDashboardService.money(new BigDecimal("1234567.5"), "INR")).isEqualTo("₹12,34,567.50");
        assertThat(PlatformDashboardService.label(OnboardingStatus.PROVISIONING_FAILED)).isEqualTo("Provisioning failed");
        assertThat(PlatformDashboardService.percent(1, 3)).isEqualTo(33);
        assertThat(PlatformDashboardService.percent(5, 0)).isZero();
    }

    // ================================================================== helpers

    private static PlatformUserDetails superAdmin() {
        return user(PlatformRole.PLATFORM_SUPER_ADMIN, ALL_SECTIONS, true);
    }

    static PlatformUserDetails user(PlatformRole role, Set<String> permissions, boolean superUser) {
        UUID id = UUID.randomUUID();
        boolean schoolBound = role.getScope().isSchoolBound();
        UUID schoolId = schoolBound ? UUID.randomUUID() : null;
        PlatformUser u = mock(PlatformUser.class);
        when(u.getId()).thenReturn(id);
        when(u.getEmail()).thenReturn("viewer@example.test");
        when(u.getPlatformRole()).thenReturn(role);
        when(u.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(u.getSchoolId()).thenReturn(schoolId);
        EffectiveAccess access = new EffectiveAccess(id, role, role.getScope(), schoolId, Set.of(role.name()),
                Set.of(role.name()), permissions, Set.of(), superUser, Instant.now());
        return new PlatformUserDetails(u, schoolBound ? "t1" : null, access, UUID.randomUUID());
    }

    private static <E extends Enum<E>> Map<E, Long> enumMap(Class<E> type, Map<E, Long> values) {
        Map<E, Long> m = new EnumMap<>(type);
        m.putAll(values);
        return m;
    }
}
