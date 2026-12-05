package com.vidya.master.analytics.dto;

import java.util.List;

/**
 * Everything the Platform Super Admin dashboard ({@code /app}) shows, built by
 * {@code PlatformDashboardService}. Contains no internal database ids, tokens or personal data
 * beyond school names and codes.
 *
 * <p>Each section is {@code null} when the viewer lacks that module's read permission (the section
 * is then not shown and its queries never run), or a {@link Section} that either holds data or
 * reports that loading failed.
 */
public record PlatformDashboard(
        String todayLabel,
        String summary,
        List<Kpi> kpis,
        Section<SchoolOverview> schools,
        Section<SubscriptionOverview> subscriptions,
        Section<RevenueOverview> revenue,
        Section<OnboardingOverview> onboarding,
        Section<List<Activity>> activity) {

    /** A section's data, or {@code failed=true} if it could not be loaded (details are only in the log). */
    public record Section<T>(T data, boolean failed) {
        public static <T> Section<T> of(T data) {
            return new Section<>(data, false);
        }

        public static <T> Section<T> error() {
            return new Section<>(null, true);
        }
    }

    /**
     * One KPI card. {@code tone} is a CSS modifier: primary, success, warning, danger or neutral.
     * There is no trend: the platform keeps no historical snapshots to compare against.
     */
    public record Kpi(String key, String label, long value, String icon, String tone, String hint) {
    }

    // ---------------------------------------------------------------- schools

    public record SchoolOverview(long total, long active, long suspendedOrInactive, long notYetActive,
                                 List<RecentSchool> recent, boolean showSubscription) {
    }

    /** {@code subscription} is null when the viewer may not see subscriptions. */
    public record RecentSchool(String name, String code, String registeredOn, String status, String statusTone,
                               String subscription, String subscriptionTone, String planName) {
    }

    // ---------------------------------------------------------------- subscriptions

    public record SubscriptionOverview(long total, long active, long trial, long expiringSoon, int expiringWithinDays,
                                       long expired, long awaitingPayment, long suspendedOrCancelled,
                                       List<Plan> plans, List<PlanShare> distribution) {
    }

    public record Plan(String name, String tier, String price) {
    }

    public record PlanShare(String name, long count, int percent) {
    }

    // ---------------------------------------------------------------- revenue

    /**
     * Payments, split by how trustworthy they are.
     *
     * @param gatewaysLive  false while the online gateways are simulated: gateway amounts are then
     *                      test records and are never counted as collected money
     * @param collected     money confirmed as received: staff-confirmed (manual) payments, plus gateway
     *                      payments only when {@code gatewaysLive}
     * @param gatewayTest   successful gateway payments while the gateways are simulated (not money)
     */
    public record RevenueOverview(boolean gatewaysLive,
                                  String collected, String collectedThisMonth, long collectedCount,
                                  String gatewayTest, String gatewayTestThisMonth, long gatewayTestCount,
                                  long pendingCount, String pendingAmount,
                                  long failedCount, long refundedCount,
                                  String chartCurrency, boolean otherCurrenciesOmitted,
                                  List<RevenueMonth> months, boolean anyPayments) {
    }

    /** One bar of the trend chart; heights are 0..{@code PlatformDashboardService#CHART_HEIGHT}. */
    public record RevenueMonth(String label, String collected, String gatewayTest,
                               int collectedHeight, int gatewayTestHeight) {
    }

    // ---------------------------------------------------------------- onboarding

    /**
     * @param stages    the dashboard buckets (each workflow state belongs to exactly one)
     * @param states    every actual workflow state with a non-zero count
     */
    public record OnboardingOverview(long total, long open, List<Stage> stages, List<Stage> states) {
    }

    public record Stage(String key, String label, long count, String tone) {
    }

    // ---------------------------------------------------------------- activity

    /** One onboarding workflow event. No user ids, emails or metadata are included. */
    public record Activity(String when, String subject, String description, String actor) {
    }
}
