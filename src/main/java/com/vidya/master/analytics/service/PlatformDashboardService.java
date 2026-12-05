package com.vidya.master.analytics.service;

import com.vidya.common.correlation.MdcKeys;
import com.vidya.master.analytics.dto.PlatformDashboard;
import com.vidya.master.analytics.dto.PlatformDashboard.Activity;
import com.vidya.master.analytics.dto.PlatformDashboard.Kpi;
import com.vidya.master.analytics.dto.PlatformDashboard.OnboardingOverview;
import com.vidya.master.analytics.dto.PlatformDashboard.Plan;
import com.vidya.master.analytics.dto.PlatformDashboard.PlanShare;
import com.vidya.master.analytics.dto.PlatformDashboard.RecentSchool;
import com.vidya.master.analytics.dto.PlatformDashboard.RevenueMonth;
import com.vidya.master.analytics.dto.PlatformDashboard.RevenueOverview;
import com.vidya.master.analytics.dto.PlatformDashboard.SchoolOverview;
import com.vidya.master.analytics.dto.PlatformDashboard.Section;
import com.vidya.master.analytics.dto.PlatformDashboard.Stage;
import com.vidya.master.analytics.dto.PlatformDashboard.SubscriptionOverview;
import com.vidya.master.analytics.repository.PlatformDashboardRepository;
import com.vidya.master.analytics.security.PlatformAnalyticsAccess;
import com.vidya.master.analytics.repository.PlatformDashboardRepository.MonthlyPaymentRow;
import com.vidya.master.analytics.repository.PlatformDashboardRepository.PaymentAggregateRow;
import com.vidya.master.analytics.repository.PlatformDashboardRepository.PlanCountRow;
import com.vidya.master.analytics.repository.PlatformDashboardRepository.SchoolRow;
import com.vidya.master.analytics.repository.PlatformDashboardRepository.SchoolSubscriptionRow;
import com.vidya.master.onboarding.entity.OnboardingStatus;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.school.entity.SchoolStatus;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.SubscriptionStatus;
import com.vidya.security.access.AccessScope;
import com.vidya.security.user.PlatformUserDetails;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Builds the Platform Super Admin dashboard from the master database.
 *
 * <h2>Who may see it</h2>
 * A PLATFORM account holding {@value #DASHBOARD_PERMISSION} (DB-resolved; {@code PLATFORM_ADMIN} has it,
 * Super Admins hold every permission). Each section additionally needs its module's read permission,
 * the same rule as the school dashboard API: schools {@code SCHOOL_READ}, subscriptions
 * {@code SUBSCRIPTION_READ}, payments {@code PAYMENT_READ}, onboarding and activity
 * {@code ONBOARDING_READ}, user accounts {@code USER_READ}. A section the viewer may not see is not
 * queried at all. Enforced here with {@link PreAuthorize}, not only by hiding things in the page.
 *
 * <h2>Data rules</h2>
 * <ul>
 *   <li>Only master-database aggregate queries (see {@link PlatformDashboardRepository}); no tenant
 *       database is opened. The number of SQL statements is fixed, whatever the data size.</li>
 *   <li>No invented numbers: no trends (there is no history to compare with), no forecasts.</li>
 *   <li>Online payment gateways are simulated until {@code vidya.payments.gateways-live=true}. Until
 *       then, only staff-confirmed (MANUAL) payments count as collected money; gateway "successes" are
 *       reported separately as test records.</li>
 *   <li>Each section loads in its own read-only transaction: one failing section shows an error state
 *       without breaking the page; details go only to the log.</li>
 * </ul>
 */
@Slf4j
@Service
public class PlatformDashboardService {

    public static final String DASHBOARD_PERMISSION = "DASHBOARD_READ";
    static final String SCHOOL_PERMISSION = "SCHOOL_READ";
    static final String SUBSCRIPTION_PERMISSION = "SUBSCRIPTION_READ";
    static final String PAYMENT_PERMISSION = "PAYMENT_READ";
    static final String ONBOARDING_PERMISSION = "ONBOARDING_READ";
    static final String USER_PERMISSION = "USER_READ";

    static final int RECENT_SCHOOLS = 6;
    static final int RECENT_ACTIVITY = 8;
    static final int TREND_MONTHS = 6;
    static final int EXPIRING_WITHIN_DAYS = 30;
    /** Height in SVG units of the tallest revenue bar. */
    public static final int CHART_HEIGHT = 120;

    /** Subscription states that mean "the school is currently subscribed". */
    static final Set<SubscriptionStatus> LIVE_SUBSCRIPTIONS = EnumSet.of(SubscriptionStatus.ACTIVE, SubscriptionStatus.TRIAL);

    /**
     * Dashboard buckets over the ACTUAL onboarding workflow states. Every {@link OnboardingStatus}
     * belongs to exactly one bucket (checked by a test).
     */
    static final List<Bucket> ONBOARDING_BUCKETS = List.of(
            new Bucket("new", "New applications", "primary", EnumSet.of(OnboardingStatus.SUBMITTED)),
            new Bucket("review", "Under review", "primary", EnumSet.of(
                    OnboardingStatus.VERIFICATION_PENDING, OnboardingStatus.VERIFIED, OnboardingStatus.PLAN_SELECTED,
                    OnboardingStatus.PAYMENT_COMPLETED, OnboardingStatus.PAYMENT_WAIVED,
                    OnboardingStatus.APPROVAL_PENDING, OnboardingStatus.APPROVED)),
            new Bucket("payment", "Payment pending", "warning", EnumSet.of(OnboardingStatus.PAYMENT_PENDING)),
            new Bucket("provisioning", "Provisioning", "primary", EnumSet.of(
                    OnboardingStatus.PROVISIONING, OnboardingStatus.PROVISIONED)),
            new Bucket("activated", "Activated", "success", EnumSet.of(OnboardingStatus.ACTIVE)),
            new Bucket("failed", "Failed", "danger", EnumSet.of(
                    OnboardingStatus.FAILED, OnboardingStatus.PROVISIONING_FAILED)),
            new Bucket("closed", "Rejected or cancelled", "neutral", EnumSet.of(
                    OnboardingStatus.REJECTED, OnboardingStatus.CANCELLED)),
            new Bucket("draft", "Drafts (not submitted)", "neutral", EnumSet.of(OnboardingStatus.DRAFT)));

    /** Buckets that count as "in onboarding" (an open application). */
    static final Set<String> OPEN_BUCKETS = Set.of("new", "review", "payment", "provisioning");

    record Bucket(String key, String label, String tone, Set<OnboardingStatus> states) {
    }

    private static final DateTimeFormatter TODAY = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.ENGLISH);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH);

    private final PlatformDashboardRepository repository;
    private final TransactionTemplate readTx;
    private final ZoneId zone;
    private final boolean gatewaysLive;
    private Clock clock = Clock.systemUTC();

    public PlatformDashboardService(PlatformDashboardRepository repository,
                                    @Qualifier("masterTransactionManager") PlatformTransactionManager masterTransactionManager,
                                    @Value("${vidya.school.timezone:Asia/Kolkata}") String zone,
                                    @Value("${vidya.payments.gateways-live:false}") boolean gatewaysLive) {
        this.repository = repository;
        this.readTx = new TransactionTemplate(masterTransactionManager);
        this.readTx.setReadOnly(true);
        this.zone = ZoneId.of(zone);
        this.gatewaysLive = gatewaysLive;
    }

    /** For tests. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    /** Whether this user may see the platform dashboard (platform workspace + dashboard permission). */
    public static boolean canView(PlatformUserDetails user) {
        return user != null && user.getScope() == AccessScope.PLATFORM && user.hasPermission(DASHBOARD_PERMISSION);
    }

    /**
     * Builds the dashboard for {@code viewer}, who must be the signed-in user.
     *
     * @throws AccessDeniedException if the signed-in user is not a platform account with the
     *                               dashboard permission
     */
    @PreAuthorize(PlatformAnalyticsAccess.PLATFORM_DASHBOARD
            + " and #viewer != null and #viewer.userId == principal.userId")
    public PlatformDashboard build(PlatformUserDetails viewer) {
        if (!canView(viewer)) {
            throw new AccessDeniedException("Platform dashboard requires a platform account with " + DASHBOARD_PERMISSION);
        }
        LocalDate today = LocalDate.now(clock.withZone(zone));

        Section<SchoolOverview> schools = viewer.hasPermission(SCHOOL_PERMISSION)
                ? load("schools", () -> schools(viewer.hasPermission(SUBSCRIPTION_PERMISSION))) : null;
        Section<SubscriptionOverview> subscriptions = viewer.hasPermission(SUBSCRIPTION_PERMISSION)
                ? load("subscriptions", () -> subscriptions(today)) : null;
        Section<RevenueOverview> revenue = viewer.hasPermission(PAYMENT_PERMISSION)
                ? load("revenue", () -> revenue(today)) : null;
        Section<OnboardingOverview> onboarding = viewer.hasPermission(ONBOARDING_PERMISSION)
                ? load("onboarding", this::onboarding) : null;
        Section<List<Activity>> activity = viewer.hasPermission(ONBOARDING_PERMISSION)
                ? load("activity", this::activity) : null;
        Section<long[]> users = viewer.hasPermission(USER_PERMISSION)
                ? load("users", this::users) : null;

        List<Kpi> kpis = kpis(schools, subscriptions, onboarding, users);
        return new PlatformDashboard(today.format(TODAY), summary(schools, onboarding), kpis,
                schools, subscriptions, revenue, onboarding, activity);
    }

    // ================================================================== sections

    private SchoolOverview schools(boolean withSubscriptions) {
        Map<SchoolStatus, Long> counts = repository.countSchoolsByStatus();
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        long active = counts.getOrDefault(SchoolStatus.ACTIVE, 0L);
        long inactive = sum(counts, SchoolStatus.SUSPENDED, SchoolStatus.DEACTIVATED, SchoolStatus.ARCHIVED);
        long notYetActive = sum(counts, SchoolStatus.DRAFT, SchoolStatus.PENDING, SchoolStatus.VERIFIED);

        List<SchoolRow> recent = repository.findRecentSchools(RECENT_SCHOOLS);
        Map<UUID, SchoolSubscriptionRow> current = Map.of();
        if (withSubscriptions && !recent.isEmpty()) {
            current = repository.findSubscriptionsOfSchools(recent.stream().map(SchoolRow::id).toList()).stream()
                    .collect(Collectors.toMap(SchoolSubscriptionRow::schoolId, r -> r,
                            (a, b) -> CURRENT_FIRST.compare(a, b) <= 0 ? a : b));
        }
        List<RecentSchool> rows = new ArrayList<>();
        for (SchoolRow s : recent) {
            SchoolSubscriptionRow sub = current.get(s.id());
            String subscription = !withSubscriptions ? null : sub == null ? "None" : label(sub.status());
            rows.add(new RecentSchool(s.name(), s.code(),
                    s.createdAt() == null ? "—" : s.createdAt().atZone(zone).format(DATE),
                    label(s.status()), schoolTone(s.status()),
                    subscription, sub == null ? "neutral" : subscriptionTone(sub.status()),
                    sub == null ? null : sub.planName()));
        }
        return new SchoolOverview(total, active, inactive, notYetActive, List.copyOf(rows), withSubscriptions);
    }

    /** The subscription that best describes a school today: live before ended, newest first. */
    private static final Comparator<SchoolSubscriptionRow> CURRENT_FIRST = Comparator
            .comparingInt((SchoolSubscriptionRow r) -> subscriptionRank(r.status()))
            .thenComparing(SchoolSubscriptionRow::startDate, Comparator.nullsLast(Comparator.reverseOrder()));

    private static int subscriptionRank(SubscriptionStatus s) {
        return switch (s) {
            case ACTIVE -> 0;
            case TRIAL -> 1;
            case PAST_DUE -> 2;
            case PAYMENT_PENDING -> 3;
            case SUSPENDED -> 4;
            case EXPIRED -> 5;
            case CANCELLED -> 6;
        };
    }

    private SubscriptionOverview subscriptions(LocalDate today) {
        Map<SubscriptionStatus, Long> counts = repository.countSubscriptionsByStatus();
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        long expiring = repository.countSubscriptionsEndingBetween(LIVE_SUBSCRIPTIONS, today,
                today.plusDays(EXPIRING_WITHIN_DAYS));

        List<Plan> plans = repository.findActivePlans().stream()
                .map(p -> new Plan(p.name(), p.tier() == null ? null : label(p.tier()), price(p.basePrice(), p.currency(), p.billingCycle())))
                .toList();

        List<PlanCountRow> byPlan = repository.countSubscriptionsByPlan(LIVE_SUBSCRIPTIONS);
        long live = byPlan.stream().mapToLong(PlanCountRow::count).sum();
        List<PlanShare> distribution = byPlan.stream()
                .map(r -> new PlanShare(r.planName() != null ? r.planName() : r.planCode(), r.count(), percent(r.count(), live)))
                .toList();

        return new SubscriptionOverview(total,
                counts.getOrDefault(SubscriptionStatus.ACTIVE, 0L),
                counts.getOrDefault(SubscriptionStatus.TRIAL, 0L),
                expiring, EXPIRING_WITHIN_DAYS,
                counts.getOrDefault(SubscriptionStatus.EXPIRED, 0L),
                sum(counts, SubscriptionStatus.PAYMENT_PENDING, SubscriptionStatus.PAST_DUE),
                sum(counts, SubscriptionStatus.SUSPENDED, SubscriptionStatus.CANCELLED),
                plans, distribution);
    }

    private RevenueOverview revenue(LocalDate today) {
        List<PaymentAggregateRow> rows = repository.aggregatePayments();

        Map<String, BigDecimal> collected = new TreeMap<>();
        Map<String, BigDecimal> gatewayTest = new TreeMap<>();
        Map<String, BigDecimal> pending = new TreeMap<>();
        long collectedCount = 0, gatewayTestCount = 0, pendingCount = 0, failed = 0, refunded = 0, any = 0;
        Map<String, Long> successCountByCurrency = new LinkedHashMap<>();

        for (PaymentAggregateRow r : rows) {
            any += r.count();
            String currency = r.currency() == null ? "INR" : r.currency();
            switch (r.status()) {
                case SUCCESS -> {
                    successCountByCurrency.merge(currency, r.count(), Long::sum);
                    if (countsAsCollected(r.provider())) {
                        collected.merge(currency, r.amount(), BigDecimal::add);
                        collectedCount += r.count();
                    } else {
                        gatewayTest.merge(currency, r.amount(), BigDecimal::add);
                        gatewayTestCount += r.count();
                    }
                }
                case INITIATED, PENDING -> {
                    pending.merge(currency, r.amount(), BigDecimal::add);
                    pendingCount += r.count();
                }
                case FAILED -> failed += r.count();
                case REFUNDED -> refunded += r.count();
                case CANCELLED -> { /* not shown */ }
            }
        }

        // Trend for the last TREND_MONTHS months, in the main currency (most successful payments).
        String chartCurrency = successCountByCurrency.entrySet().stream()
                .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("INR");
        YearMonth thisMonth = YearMonth.from(today);
        YearMonth first = thisMonth.minusMonths(TREND_MONTHS - 1L);
        Instant since = first.atDay(1).atStartOfDay(zone).toInstant();
        Map<YearMonth, BigDecimal[]> byMonth = new LinkedHashMap<>();
        for (YearMonth m = first; !m.isAfter(thisMonth); m = m.plusMonths(1)) {
            byMonth.put(m, new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
        }
        Map<String, BigDecimal[]> thisMonthByCurrency = new TreeMap<>();
        for (MonthlyPaymentRow r : repository.sumSuccessfulPaymentsByMonth(since, zone.getId())) {
            YearMonth m = YearMonth.parse(r.month());
            boolean asCollected = r.manual() || gatewaysLive;
            String currency = r.currency() == null ? "INR" : r.currency();
            if (m.equals(thisMonth)) {
                BigDecimal[] t = thisMonthByCurrency.computeIfAbsent(currency, c -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
                t[asCollected ? 0 : 1] = t[asCollected ? 0 : 1].add(r.amount());
            }
            if (currency.equals(chartCurrency) && byMonth.containsKey(m)) {
                BigDecimal[] v = byMonth.get(m);
                v[asCollected ? 0 : 1] = v[asCollected ? 0 : 1].add(r.amount());
            }
        }
        BigDecimal max = byMonth.values().stream().map(v -> v[0].add(v[1])).max(BigDecimal::compareTo).orElse(BigDecimal.ZERO);
        List<RevenueMonth> months = new ArrayList<>();
        byMonth.forEach((m, v) -> months.add(new RevenueMonth(m.format(MONTH),
                money(v[0], chartCurrency), money(v[1], chartCurrency), height(v[0], max), height(v[1], max))));

        Map<String, BigDecimal> collectedThisMonth = new TreeMap<>();
        Map<String, BigDecimal> gatewayThisMonth = new TreeMap<>();
        thisMonthByCurrency.forEach((c, v) -> {
            collectedThisMonth.put(c, v[0]);
            gatewayThisMonth.put(c, v[1]);
        });

        return new RevenueOverview(gatewaysLive,
                money(collected), money(collectedThisMonth), collectedCount,
                money(gatewayTest), money(gatewayThisMonth), gatewayTestCount,
                pendingCount, money(pending),
                failed, refunded,
                chartCurrency, successCountByCurrency.size() > 1,
                List.copyOf(months), any > 0);
    }

    /** Staff-confirmed manual payments are money received; gateway payments only once gateways are live. */
    private boolean countsAsCollected(PaymentProvider provider) {
        return provider == PaymentProvider.MANUAL || gatewaysLive;
    }

    private OnboardingOverview onboarding() {
        Map<OnboardingStatus, Long> counts = repository.countOnboardingsByStatus();
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        List<Stage> stages = new ArrayList<>();
        long open = 0;
        for (Bucket b : ONBOARDING_BUCKETS) {
            long n = b.states().stream().mapToLong(s -> counts.getOrDefault(s, 0L)).sum();
            stages.add(new Stage(b.key(), b.label(), n, b.tone()));
            if (OPEN_BUCKETS.contains(b.key())) {
                open += n;
            }
        }
        List<Stage> states = new ArrayList<>();
        for (OnboardingStatus s : OnboardingStatus.values()) {
            long n = counts.getOrDefault(s, 0L);
            if (n > 0) {
                states.add(new Stage(s.name(), label(s), n, bucketOf(s).tone()));
            }
        }
        return new OnboardingOverview(total, open, List.copyOf(stages), List.copyOf(states));
    }

    static Bucket bucketOf(OnboardingStatus status) {
        return ONBOARDING_BUCKETS.stream().filter(b -> b.states().contains(status)).findFirst()
                .orElseThrow(() -> new IllegalStateException("Onboarding state without bucket: " + status));
    }

    private List<Activity> activity() {
        return repository.findRecentOnboardingActivity(RECENT_ACTIVITY).stream()
                .map(a -> new Activity(
                        a.createdAt() == null ? "—" : a.createdAt().atZone(zone).format(DATE_TIME),
                        a.schoolName() != null ? a.schoolName() : a.onboardingCode(),
                        describe(a.action(), a.previousStatus(), a.newStatus()),
                        actor(a.performedByType())))
                .toList();
    }

    private long[] users() {
        var counts = repository.countUsersByStatus();
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        return new long[]{total, counts.getOrDefault(com.vidya.security.entity.UserStatus.ACTIVE, 0L)};
    }

    // ================================================================== KPI cards and summary

    private static List<Kpi> kpis(Section<SchoolOverview> schools, Section<SubscriptionOverview> subscriptions,
                                  Section<OnboardingOverview> onboarding, Section<long[]> users) {
        List<Kpi> kpis = new ArrayList<>();
        if (ok(schools)) {
            SchoolOverview s = schools.data();
            kpis.add(new Kpi("schools-total", "Registered schools", s.total(), "building", "primary", "All statuses"));
            kpis.add(new Kpi("schools-active", "Active schools", s.active(), "shield", "success", "Status active"));
            kpis.add(new Kpi("schools-inactive", "Suspended or inactive", s.suspendedOrInactive(), "lock",
                    s.suspendedOrInactive() > 0 ? "warning" : "neutral", "Suspended, deactivated or archived"));
        }
        if (ok(onboarding)) {
            kpis.add(new Kpi("onboarding-open", "In onboarding", onboarding.data().open(), "clipboard", "primary",
                    "Open applications"));
        }
        if (ok(subscriptions)) {
            SubscriptionOverview s = subscriptions.data();
            kpis.add(new Kpi("subscriptions-active", "Active subscriptions", s.active(), "credit-card", "success",
                    s.trial() > 0 ? s.trial() + " more on trial" : "Paid and current"));
            kpis.add(new Kpi("subscriptions-expired", "Expired subscriptions", s.expired(), "calendar-check",
                    s.expired() > 0 ? "danger" : "neutral", "Not renewed"));
        }
        if (ok(users)) {
            kpis.add(new Kpi("users", "User accounts", users.data()[0], "users", "primary",
                    users.data()[1] + " active, all workspaces"));
        }
        return List.copyOf(kpis);
    }

    private static String summary(Section<SchoolOverview> schools, Section<OnboardingOverview> onboarding) {
        List<String> parts = new ArrayList<>();
        if (ok(schools)) {
            SchoolOverview s = schools.data();
            parts.add(s.total() == 0 ? "No schools are registered yet."
                    : plural(s.total(), "school") + " registered, " + s.active() + " active.");
        }
        if (ok(onboarding)) {
            long open = onboarding.data().open();
            parts.add(open == 0 ? "No onboarding applications are waiting."
                    : plural(open, "onboarding application") + " in progress.");
        }
        return parts.isEmpty() ? "Here is an overview of the platform." : String.join(" ", parts);
    }

    // ================================================================== helpers

    private <T> Section<T> load(String name, Supplier<T> loader) {
        try {
            return Section.of(readTx.execute(status -> loader.get()));
        } catch (RuntimeException ex) {
            log.error("[{}] Platform dashboard section '{}' could not be loaded", MDC.get(MdcKeys.CORRELATION_ID), name, ex);
            return Section.error();
        }
    }

    private static boolean ok(Section<?> section) {
        return section != null && !section.failed() && section.data() != null;
    }

    @SafeVarargs
    private static <E extends Enum<E>> long sum(Map<E, Long> counts, E... keys) {
        long n = 0;
        for (E k : keys) {
            n += counts.getOrDefault(k, 0L);
        }
        return n;
    }

    static int percent(long part, long whole) {
        return whole <= 0 ? 0 : (int) Math.round(part * 100.0 / whole);
    }

    static int height(BigDecimal value, BigDecimal max) {
        if (max.signum() <= 0 || value.signum() <= 0) {
            return 0;
        }
        int h = value.multiply(BigDecimal.valueOf(CHART_HEIGHT)).divide(max, 0, RoundingMode.HALF_UP).intValue();
        return Math.max(h, 2); // keep tiny non-zero amounts visible
    }

    /** "PAYMENT_PENDING" → "Payment pending". */
    static String label(Enum<?> value) {
        return label(value.name());
    }

    static String label(String code) {
        if (code == null || code.isBlank()) {
            return "";
        }
        String s = code.replace('_', ' ').toLowerCase(Locale.ROOT).trim();
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String describe(String action, String from, String to) {
        if (from != null && to != null && !from.equals(to)) {
            return label(from) + " → " + label(to);
        }
        if (to != null) {
            return label(action) + " (" + label(to) + ")";
        }
        return label(action);
    }

    private static String actor(String performerType) {
        if (performerType == null) {
            return "System";
        }
        return switch (performerType) {
            case "PLATFORM_USER" -> "Platform team";
            case "COMMUNITY_MEMBER" -> "Partner";
            case "SYSTEM" -> "System";
            default -> label(performerType);
        };
    }

    private static String schoolTone(SchoolStatus s) {
        return switch (s) {
            case ACTIVE -> "success";
            case DRAFT, PENDING, VERIFIED -> "primary";
            case SUSPENDED -> "warning";
            case DEACTIVATED, ARCHIVED -> "neutral";
        };
    }

    private static String subscriptionTone(SubscriptionStatus s) {
        return switch (s) {
            case ACTIVE -> "success";
            case TRIAL -> "primary";
            case PAYMENT_PENDING, PAST_DUE -> "warning";
            case SUSPENDED, EXPIRED -> "danger";
            case CANCELLED -> "neutral";
        };
    }

    private static String plural(long n, String noun) {
        return n + " " + noun + (n == 1 ? "" : "s");
    }

    private static String price(BigDecimal amount, String currency, BillingCycle cycle) {
        if (amount == null) {
            return "—";
        }
        if (amount.signum() == 0) {
            return "Free";
        }
        String suffix = cycle == null ? "" : switch (cycle) {
            case MONTHLY -> " / month";
            case QUARTERLY -> " / quarter";
            case ANNUAL -> " / year";
            case ONE_TIME -> " one-time";
        };
        return money(amount, currency) + suffix;
    }

    /** Amounts per currency, e.g. "₹12,500.00" or "₹12,500.00 + USD 40.00"; "₹0.00" when empty. */
    static String money(Map<String, BigDecimal> byCurrency) {
        List<String> parts = byCurrency.entrySet().stream()
                .filter(e -> e.getValue() != null && e.getValue().signum() != 0)
                .map(e -> money(e.getValue(), e.getKey()))
                .toList();
        return parts.isEmpty() ? money(BigDecimal.ZERO, "INR") : String.join(" + ", parts);
    }

    /** "₹12,34,567.50" for INR; other currencies as "USD 40.00". Indian digit grouping (lakh, crore). */
    static String money(BigDecimal amount, String currencyCode) {
        String code = currencyCode == null || currencyCode.isBlank() ? "INR" : currencyCode.trim().toUpperCase(Locale.ROOT);
        BigDecimal value = (amount == null ? BigDecimal.ZERO : amount).setScale(2, RoundingMode.HALF_UP);
        String plain = value.abs().toPlainString();
        int dot = plain.indexOf('.');
        String digits = plain.substring(0, dot);
        StringBuilder grouped = new StringBuilder();
        if (digits.length() <= 3) {
            grouped.append(digits);
        } else {
            String head = digits.substring(0, digits.length() - 3);
            for (int i = 0; i < head.length(); i++) {
                if (i > 0 && (head.length() - i) % 2 == 0) {
                    grouped.append(',');
                }
                grouped.append(head.charAt(i));
            }
            grouped.append(',').append(digits, digits.length() - 3, digits.length());
        }
        String number = (value.signum() < 0 ? "-" : "") + grouped + plain.substring(dot);
        return "INR".equals(code) ? "₹" + number : code + " " + number;
    }
}
