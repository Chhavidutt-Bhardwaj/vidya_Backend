package com.vidya.master.payment.reporting;

import com.vidya.master.payment.management.PaymentManagementViews.SchoolRef;
import com.vidya.master.payment.reporting.PaymentReportViews.PaymentHistory;
import com.vidya.master.payment.reporting.PaymentReportViews.RefundRow;
import com.vidya.master.payment.reporting.PaymentReportViews.RefundTotal;
import com.vidya.master.payment.reporting.PaymentReportViews.ReportFilter;
import com.vidya.master.payment.reporting.PaymentReportViews.SchoolRow;
import com.vidya.master.payment.reporting.PaymentReportViews.SnapshotRow;
import com.vidya.master.payment.reporting.PaymentReportViews.Summary;
import com.vidya.master.payment.security.PaymentAccess;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-only platform payment reports ({@code /app/payments/reports} and their CSV exports).
 *
 * <p>Every method is authorized here with {@link PaymentAccess#PLATFORM_READ} ({@code PAYMENT_READ} on a platform
 * account), in addition to the same rule on the web handlers, so a school or community account is refused even when it
 * holds {@code PAYMENT_READ} through its role or a GRANT override. Nothing here changes data. Results are view records
 * ({@link PaymentReportViews}), never entities.
 */
public interface PaymentReportService {

    /** Sort keys of the school breakdown. */
    List<String> SCHOOL_SORTS = List.of("actual", "simulated", "initiated", "school");

    /** Whether gateway payments are live money ({@code vidya.payments.gateways-live}); false while they are simulated. */
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    boolean gatewaysLive();

    /** R1 per currency (actual and simulated apart) and R2 per provider and currency, from one aggregate query. */
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    Summary summary(ReportFilter filter);

    /** Status snapshot of the payments initiated in the period (current status, not event flow). */
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    List<SnapshotRow> snapshot(ReportFilter filter);

    /** R3: school and currency rows, sorted by one of {@link #SCHOOL_SORTS} (unknown keys sort by actual gross). */
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    Page<SchoolRow> schools(ReportFilter filter, String sort, boolean ascending, Pageable pageable);

    /** R6: refunded payments, newest refund first. */
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    Page<RefundRow> refunds(ReportFilter filter, Pageable pageable);

    /** R6 totals per currency, actual and simulated refunds apart (the same figures as the summary's refunds). */
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    List<RefundTotal> refundTotals(ReportFilter filter);

    /** R4: payments of a subscription, or empty when no subscription has this id. */
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    Optional<PaymentHistory> subscriptionHistory(UUID subscriptionId);

    /** R5: payments of an onboarding application (by code, case-insensitive), or empty when none has this code. */
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    Optional<PaymentHistory> onboardingHistory(String onboardingCode);

    /** The school with this code (case-insensitive), for the school filter. */
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    Optional<SchoolRef> school(String schoolCode);
}
