package com.vidya.master.payment.reporting;

import com.vidya.master.payment.reporting.ReconciliationViews.Counts;
import com.vidya.master.payment.reporting.ReconciliationViews.Criteria;
import com.vidya.master.payment.reporting.ReconciliationViews.ExceptionRow;
import com.vidya.master.payment.reporting.ReconciliationViews.Sort;
import com.vidya.master.payment.reporting.ReconciliationViews.Thresholds;
import com.vidya.master.payment.security.PaymentAccess;
import com.vidya.master.payment.service.PaymentRules;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;

import java.time.Duration;
import java.util.List;

/**
 * Read-only payment reconciliation report ({@code /app/payments/reconciliation}): exceptions A1–A12 (and B1/B2) found in
 * the existing payment, audit, subscription and onboarding data. It is computed on demand: nothing is scheduled, polled,
 * cancelled or changed, and no gateway is called.
 *
 * <p>Every method is authorized here with {@link PaymentAccess#PLATFORM_READ}, in addition to the web handlers.
 */
public interface PaymentReconciliationService {

    /** Default age of an open gateway payment to report: the platform's gateway cancellation age (24 hours). */
    Duration GATEWAY_STUCK_AFTER = PaymentRules.GATEWAY_CANCEL_AFTER;

    /** Default age of an open manual payment to report (24 hours: the initial reporting threshold). */
    Duration MANUAL_STUCK_AFTER = Duration.ofHours(24);

    /** Stuck-age choices (hours) offered by the filter; the first is the default. */
    List<Integer> STUCK_HOURS = List.of(24, 48, 72, 168);

    /** The thresholds a criteria's stuck-age choice results in (never below the defaults). */
    Thresholds thresholds(int stuckHours);

    /** One page of exceptions matching the criteria. */
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    Page<ExceptionRow> exceptions(Criteria criteria, Sort sort, Pageable pageable);

    /** Exceptions per category matching the criteria (the category filter ignored, so every category can be counted). */
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    Counts counts(Criteria criteria);
}
