package com.vidya.master.payment.reporting;

import com.vidya.master.payment.reporting.repository.PaymentReconciliationRepository;
import com.vidya.master.payment.reporting.repository.ReportSql;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.reporting.repository.PaymentReconciliationRepository.Query;
import com.vidya.master.payment.reporting.repository.PaymentReconciliationRepository.Row;
import com.vidya.master.payment.reporting.ReconciliationViews.Counts;
import com.vidya.master.payment.reporting.ReconciliationViews.Criteria;
import com.vidya.master.payment.reporting.ReconciliationViews.ExceptionRow;
import com.vidya.master.payment.reporting.ReconciliationViews.ExceptionType;
import com.vidya.master.payment.reporting.ReconciliationViews.Sort;
import com.vidya.master.payment.reporting.ReconciliationViews.Thresholds;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Read-only reconciliation report. Detection runs in PostgreSQL ({@link PaymentReconciliationRepository}); this class sets
 * the thresholds and writes each row's description from fixed text and the platform's own values. Nothing is changed.
 */
@Service
public class PaymentReconciliationServiceImpl implements PaymentReconciliationService {

    private final PaymentReconciliationRepository repository;
    private final boolean gatewaysLive;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public PaymentReconciliationServiceImpl(PaymentReconciliationRepository repository,
                                            @Value("${vidya.payments.gateways-live:false}") boolean gatewaysLive) {
        this(repository, gatewaysLive, Clock.systemUTC());
    }

    PaymentReconciliationServiceImpl(PaymentReconciliationRepository repository, boolean gatewaysLive, Clock clock) {
        this.repository = repository;
        this.gatewaysLive = gatewaysLive;
        this.clock = clock;
    }

    @Override
    public Thresholds thresholds(int stuckHours) {
        Duration chosen = Duration.ofHours(Math.max(0, stuckHours));
        return new Thresholds(max(GATEWAY_STUCK_AFTER, chosen), max(MANUAL_STUCK_AFTER, chosen));
    }

    private static Duration max(Duration a, Duration b) {
        return a.compareTo(b) >= 0 ? a : b;
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Page<ExceptionRow> exceptions(Criteria criteria, Sort sort, Pageable pageable) {
        Thresholds thresholds = thresholds(criteria.stuckHours());
        Query query = query(criteria, criteria.type() == null ? List.of(ExceptionType.values()) : List.of(criteria.type()),
                thresholds);
        long total = repository.counts(query).values().stream().mapToLong(Long::longValue).sum();
        if (total == 0) {
            return new PageImpl<>(List.of(), pageable, 0);
        }
        List<ExceptionRow> rows = repository.page(query, sort, pageable.getOffset(), pageable.getPageSize()).stream()
                .map(r -> row(r, thresholds)).toList();
        return new PageImpl<>(rows, pageable, total);
    }

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Counts counts(Criteria criteria) {
        Map<ExceptionType, Long> counts = repository.counts(query(criteria, List.of(ExceptionType.values()),
                thresholds(criteria.stuckHours())));
        return new Counts(counts);
    }

    private Query query(Criteria c, List<ExceptionType> types, Thresholds thresholds) {
        Instant now = clock.instant();
        PaymentReportViews.ReportFilter range = new PaymentReportViews.ReportFilter(c.from(), c.to(), null, null, null);
        return new Query(types, c.schoolId(), c.provider() == null ? null : c.provider().name(), range.fromInstant(),
                range.toExclusive(), now.minus(thresholds.gateway()), now.minus(thresholds.manual()), gatewaysLive);
    }

    // ====================================================================== description

    ExceptionRow row(Row r, Thresholds thresholds) {
        PaymentProvider provider = ReportSql.enumOf(PaymentProvider.class, r.provider());
        boolean simulated = provider != null && provider != PaymentProvider.MANUAL && !gatewaysLive;
        return new ExceptionRow(r.type(), r.paymentId(), r.transactionCode(),
                PaymentReportServiceImpl.schoolRef(r.schoolId(), r.schoolCode(), r.schoolName(), r.schoolStatus()),
                r.amount(), r.currency(), provider, simulated, r.eventAt(), r.subscriptionId(), r.subscriptionCode(),
                r.onboardingCode(), describe(r, provider, thresholds));
    }

    static String describe(Row r, PaymentProvider provider, Thresholds thresholds) {
        String subscription = r.subscriptionCode() == null ? "its subscription" : "subscription " + r.subscriptionCode();
        String application = r.onboardingCode() == null ? "its onboarding application" : "onboarding application " + r.onboardingCode();
        return switch (r.type()) {
            case LATE_SUCCESS_AFTER_CANCEL -> "A gateway success arrived after this payment was cancelled" + events(r.n())
                    + ". The payment stays cancelled; check with the gateway whether money was captured.";
            case LATE_SUCCESS_AFTER_FAILURE -> "A gateway success arrived after this payment was recorded as failed" + events(r.n())
                    + ". The payment stays failed; check with the gateway whether money was captured.";
            case SUCCESS_FOR_PAID_SUBSCRIPTION -> "A gateway success arrived for " + subscription
                    + ", which another payment had already paid" + events(r.n())
                    + ". This payment was not changed; check with the gateway whether money was captured twice.";
            case REFUSED_SUCCESS_AMOUNT_MISMATCH -> "A gateway success was refused because its amount or currency did not match "
                    + "this payment" + events(r.n()) + ". Nothing was changed; check the amount with the gateway.";
            case STUCK_OPEN_PAYMENT -> stuck(r, provider, thresholds);
            case SUCCESS_ONBOARDING_NOT_ADVANCED -> "The payment succeeded, but " + application + " is still "
                    + label(r.onboardingStatus()) + ": the payment was not applied to it.";
            case ONBOARDING_PAID_WITHOUT_PAYMENT -> "The application is " + label(r.onboardingStatus())
                    + " but has no successful payment and no recorded payment waiver.";
            case AMOUNT_DIFFERS_FROM_SUBSCRIPTION -> "Paid " + money(r.currency(), r.amount()) + " but " + subscription
                    + " costs " + money(r.subscriptionCurrency(), r.subscriptionAmount()) + ".";
            case SCHOOL_LINK_MISMATCH -> "The payment's school differs from the school of " + switch (String.valueOf(r.info())) {
                case "BOTH" -> "its subscription and its onboarding application";
                case "SUBSCRIPTION" -> "its subscription";
                default -> "its onboarding application";
            } + ".";
            case MULTIPLE_SUCCESS_FOR_SUBSCRIPTION -> subscription.substring(0, 1).toUpperCase(Locale.ROOT) + subscription.substring(1)
                    + " has " + r.n() + " successful payments; only one is expected.";
            case MISSING_PROVIDER_REFERENCE -> switch (String.valueOf(r.info())) {
                case "BOTH" -> "Successful gateway payment with no provider payment id and no provider order id.";
                case "PAYMENT" -> "Successful gateway payment with no provider payment id.";
                default -> "Gateway payment with no provider order id.";
            };
            case DUPLICATE_PROVIDER_ORDER -> "Its provider order id is also recorded on " + r.n() + " other payment"
                    + (r.n() == 1 ? "" : "s") + ".";
            case REFUNDED_SERVICE_ACTIVE -> "Review: the payment was refunded, but " + switch (String.valueOf(r.info())) {
                case "BOTH" -> subscription + " is still " + label(r.subscriptionStatus()) + " and " + application
                        + " is " + label(r.onboardingStatus());
                case "SUBSCRIPTION" -> subscription + " is still " + label(r.subscriptionStatus());
                default -> application + " is " + label(r.onboardingStatus());
            } + ". A refund does not change the subscription or the application; not a confirmed error.";
            case REFUND_NOT_VERIFIED -> switch (String.valueOf(r.info())) {
                case "SIMULATED" -> "Review: simulated gateway refund. The gateway is simulated, so no money was returned.";
                case "GATEWAY" -> "Review: gateway refund recorded from the gateway's reply only; not independently verified.";
                default -> "Review: manual refund recorded without an offline reference. It is not treated as failed; "
                        + "check the bank record.";
            };
        };
    }

    private static String stuck(Row r, PaymentProvider provider, Thresholds thresholds) {
        String status = label(r.info());
        if (provider == PaymentProvider.MANUAL) {
            return "Manual payment still " + status + " after more than " + thresholds.manualHours()
                    + " hours; confirm or cancel it once the money is checked.";
        }
        if ("PENDING".equals(r.info())) {
            return "Needs gateway check: pending for more than " + thresholds.gatewayHours() + " hours since it was initiated.";
        }
        return "Gateway payment still initiated after more than " + thresholds.gatewayHours() + " hours.";
    }

    private static String events(long n) {
        return n > 1 ? " (" + n + " events)" : "";
    }

    private static String label(String status) {
        return status == null ? "unknown" : status.toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    static String money(String currency, BigDecimal amount) {
        if (amount == null) {
            return "—";
        }
        DecimalFormat f = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.ENGLISH));
        return (currency == null || currency.isBlank() ? "INR" : currency.strip().toUpperCase(Locale.ROOT)) + " "
                + f.format(amount.setScale(2, RoundingMode.HALF_UP));
    }
}
