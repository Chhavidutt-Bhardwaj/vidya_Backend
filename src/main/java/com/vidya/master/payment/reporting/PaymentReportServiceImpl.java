package com.vidya.master.payment.reporting;

import com.vidya.master.payment.reporting.repository.PaymentReportRepository;
import com.vidya.master.payment.reporting.repository.ReportSql;
import com.vidya.master.onboarding.entity.SchoolOnboarding;
import com.vidya.master.onboarding.repository.SchoolOnboardingRepository;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.payment.management.PaymentManagementViews.SchoolRef;
import com.vidya.master.payment.reporting.repository.PaymentReportRepository.FlowRow;
import com.vidya.master.payment.reporting.repository.PaymentReportRepository.HistoryRow;
import com.vidya.master.payment.reporting.repository.PaymentReportRepository.SchoolAggRow;
import com.vidya.master.payment.reporting.repository.PaymentReportRepository.SnapshotAggRow;
import com.vidya.master.payment.reporting.PaymentReportViews.CurrencySummary;
import com.vidya.master.payment.reporting.PaymentReportViews.FlowFigures;
import com.vidya.master.payment.reporting.PaymentReportViews.HistoryLine;
import com.vidya.master.payment.reporting.PaymentReportViews.Money;
import com.vidya.master.payment.reporting.PaymentReportViews.PaymentHistory;
import com.vidya.master.payment.reporting.PaymentReportViews.ProviderRow;
import com.vidya.master.payment.reporting.PaymentReportViews.RefundRow;
import com.vidya.master.payment.reporting.PaymentReportViews.RefundTotal;
import com.vidya.master.payment.reporting.PaymentReportViews.ReportFilter;
import com.vidya.master.payment.reporting.PaymentReportViews.SchoolRow;
import com.vidya.master.payment.reporting.PaymentReportViews.SnapshotRow;
import com.vidya.master.payment.reporting.PaymentReportViews.Summary;
import com.vidya.master.school.entity.School;
import com.vidya.master.school.repository.SchoolRepository;
import com.vidya.master.subscription.entity.SchoolSubscription;
import com.vidya.master.subscription.repository.SchoolSubscriptionRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Read-only payment reports. Every method runs in a read-only transaction on the master database and is authorized on
 * {@link PaymentReportService}. Totals come from {@link PaymentReportRepository}'s aggregate queries; this class only
 * arranges them (actual vs simulated, per currency) into view records.
 */
@Service
public class PaymentReportServiceImpl implements PaymentReportService {

    private final PaymentReportRepository reports;
    private final SchoolRepository schoolRepository;
    private final SchoolSubscriptionRepository subscriptionRepository;
    private final SchoolOnboardingRepository onboardingRepository;
    private final boolean gatewaysLive;

    public PaymentReportServiceImpl(PaymentReportRepository reports, SchoolRepository schoolRepository,
                                    SchoolSubscriptionRepository subscriptionRepository,
                                    SchoolOnboardingRepository onboardingRepository,
                                    @Value("${vidya.payments.gateways-live:false}") boolean gatewaysLive) {
        this.reports = reports;
        this.schoolRepository = schoolRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.onboardingRepository = onboardingRepository;
        this.gatewaysLive = gatewaysLive;
    }

    @Override
    public boolean gatewaysLive() {
        return gatewaysLive;
    }

    /** Whether a provider's money is actual: MANUAL always, gateways only when live. */
    boolean actual(PaymentProvider provider) {
        return provider == PaymentProvider.MANUAL || gatewaysLive;
    }

    // ====================================================================== R1 / R2

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Summary summary(ReportFilter filter) {
        return summarize(reports.flowByProvider(filter));
    }

    Summary summarize(List<FlowRow> rows) {
        Map<String, FlowFigures[]> byCurrency = new TreeMap<>();
        List<ProviderRow> providers = new ArrayList<>();
        for (FlowRow r : rows) {
            PaymentProvider provider = ReportSql.enumOf(PaymentProvider.class, r.provider());
            boolean actual = actual(provider);
            FlowFigures figures = new FlowFigures(new Money(r.ic(), r.ia()), new Money(r.gc(), r.ga()),
                    new Money(r.rc(), r.ra()), new Money(r.fc(), r.fa()), new Money(r.cc(), r.ca()), new Money(r.oc(), r.oa()));
            providers.add(new ProviderRow(provider, r.currency(), actual, figures));
            FlowFigures[] pair = byCurrency.computeIfAbsent(r.currency(), c -> new FlowFigures[]{FlowFigures.ZERO, FlowFigures.ZERO});
            pair[actual ? 0 : 1] = pair[actual ? 0 : 1].plus(figures);
        }
        List<CurrencySummary> currencies = byCurrency.entrySet().stream()
                .map(e -> new CurrencySummary(e.getKey(), e.getValue()[0], e.getValue()[1])).toList();
        return new Summary(gatewaysLive, currencies, providers);
    }

    // ====================================================================== snapshot

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public List<SnapshotRow> snapshot(ReportFilter filter) {
        // currency -> status -> [actual, simulated]
        Map<String, Map<PaymentStatus, Money[]>> grid = new TreeMap<>();
        for (SnapshotAggRow r : reports.snapshot(filter, gatewaysLive)) {
            PaymentStatus status = ReportSql.enumOf(PaymentStatus.class, r.status());
            if (status == null) {
                continue;
            }
            Money[] cell = grid.computeIfAbsent(r.currency(), c -> new EnumMap<>(PaymentStatus.class))
                    .computeIfAbsent(status, s -> new Money[]{Money.ZERO, Money.ZERO});
            cell[r.actual() ? 0 : 1] = cell[r.actual() ? 0 : 1].plus(new Money(r.count(), r.amount()));
        }
        List<SnapshotRow> rows = new ArrayList<>();
        grid.forEach((currency, statuses) -> statuses.forEach((status, cell) ->
                rows.add(new SnapshotRow(currency, status, cell[0], cell[1]))));
        return rows;
    }

    // ====================================================================== R3

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Page<SchoolRow> schools(ReportFilter filter, String sort, boolean ascending, Pageable pageable) {
        String key = sort != null && SCHOOL_SORTS.contains(sort) ? sort : "actual";
        long total = reports.schoolCount(filter, gatewaysLive);
        if (total == 0) {
            return new PageImpl<>(List.of(), pageable, 0);
        }
        List<SchoolRow> rows = reports.schoolPage(filter, gatewaysLive, key, ascending, pageable.getOffset(), pageable.getPageSize())
                .stream().map(PaymentReportServiceImpl::schoolRow).toList();
        return new PageImpl<>(rows, pageable, total);
    }

    private static SchoolRow schoolRow(SchoolAggRow r) {
        return new SchoolRow(schoolRef(r.schoolId(), r.schoolCode(), r.schoolName(), r.schoolStatus()), r.currency(),
                new Money(r.ic(), r.ia()), new Money(r.agc(), r.aga()), new Money(r.arc(), r.ara()),
                new Money(r.sgc(), r.sga()), new Money(r.src(), r.sra()), new Money(r.fc(), r.fa()),
                new Money(r.cc(), r.ca()), new Money(r.oc(), r.oa()));
    }

    // ====================================================================== R6

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Page<RefundRow> refunds(ReportFilter filter, Pageable pageable) {
        long total = reports.refundCount(filter);
        if (total == 0) {
            return new PageImpl<>(List.of(), pageable, 0);
        }
        List<RefundRow> rows = reports.refundPage(filter, pageable.getOffset(), pageable.getPageSize()).stream()
                .map(r -> {
                    PaymentProvider provider = ReportSql.enumOf(PaymentProvider.class, r.provider());
                    return new RefundRow(r.paymentId(), r.transactionCode(),
                            schoolRef(r.schoolId(), r.schoolCode(), r.schoolName(), r.schoolStatus()), r.amount(), r.currency(),
                            provider, actual(provider), r.refundedAt(), r.fromAudit(), r.refundId(), r.offline());
                }).toList();
        return new PageImpl<>(rows, pageable, total);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public List<RefundTotal> refundTotals(ReportFilter filter) {
        return summarize(reports.flowByProvider(filter)).refundTotals();
    }

    // ====================================================================== R4 / R5

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Optional<PaymentHistory> subscriptionHistory(UUID subscriptionId) {
        if (subscriptionId == null) {
            return Optional.empty();
        }
        Optional<SchoolSubscription> found = subscriptionRepository.findById(subscriptionId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        SchoolSubscription s = found.get();
        School school = s.getSchoolId() == null ? null : schoolRepository.findById(s.getSchoolId()).orElse(null);
        return Optional.of(new PaymentHistory("subscription", s.getSubscriptionCode(), s.getId(),
                s.getStatus() == null ? null : s.getStatus().name(), schoolRef(school, s.getSchoolId()),
                lines(reports.history("subscription_id", s.getId()))));
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Optional<PaymentHistory> onboardingHistory(String onboardingCode) {
        if (onboardingCode == null || onboardingCode.isBlank()) {
            return Optional.empty();
        }
        String code = onboardingCode.strip();
        Optional<SchoolOnboarding> found = onboardingRepository.findByOnboardingCode(code)
                .or(() -> onboardingRepository.findByOnboardingCode(code.toUpperCase(Locale.ROOT)));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        SchoolOnboarding o = found.get();
        School school = o.getSchool();
        return Optional.of(new PaymentHistory("onboarding", o.getOnboardingCode(), null,
                o.getStatus() == null ? null : o.getStatus().name(), schoolRef(school, school == null ? null : school.getId()),
                lines(reports.history("onboarding_id", o.getId()))));
    }

    private List<HistoryLine> lines(List<HistoryRow> rows) {
        return rows.stream().map(r -> {
            PaymentProvider provider = ReportSql.enumOf(PaymentProvider.class, r.provider());
            return new HistoryLine(r.paymentId(), r.transactionCode(), r.amount(), r.currency(),
                    ReportSql.enumOf(PaymentStatus.class, r.status()), provider, actual(provider), r.initiatedAt(),
                    r.completedAt(), r.refundedAt());
        }).toList();
    }

    // ====================================================================== schools

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Optional<SchoolRef> school(String schoolCode) {
        if (schoolCode == null || schoolCode.isBlank()) {
            return Optional.empty();
        }
        String code = schoolCode.strip();
        return schoolRepository.findBySchoolCode(code)
                .or(() -> schoolRepository.findBySchoolCode(code.toUpperCase(Locale.ROOT)))
                .map(s -> schoolRef(s, s.getId()));
    }

    static SchoolRef schoolRef(UUID id, String code, String name, String status) {
        return code == null && name == null ? new SchoolRef(id, null, "Unknown school", null) : new SchoolRef(id, code, name, status);
    }

    private static SchoolRef schoolRef(School school, UUID id) {
        return school == null ? new SchoolRef(id, null, "Unknown school", null)
                : new SchoolRef(school.getId(), school.getSchoolCode(), school.getSchoolName(),
                school.getStatus() == null ? null : school.getStatus().name());
    }
}
