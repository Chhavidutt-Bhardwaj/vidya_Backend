package com.vidya.master.payment.management;

import com.vidya.master.payment.management.PaymentManagementViews.Criteria;
import com.vidya.master.payment.management.PaymentManagementViews.Detail;
import com.vidya.master.payment.management.PaymentManagementViews.Row;
import com.vidya.master.payment.management.PaymentManagementViews.SchoolRef;
import com.vidya.master.payment.security.PaymentAccess;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;

import java.util.Optional;
import java.util.UUID;

/**
 * Read-only platform view of every school's payments: the {@code /app/payments} pages.
 *
 * <p>Every method is authorized here with {@link PaymentAccess#PLATFORM_READ} ({@code PAYMENT_READ} on a platform
 * account), in addition to the same rule on the web handlers. Nothing here changes a payment, a subscription or an
 * application: the payment page's operations go through {@link PlatformPaymentOperationsService}, and every other
 * change stays in {@link com.vidya.master.payment.service.PaymentService}. Results are view
 * records ({@link PaymentManagementViews}), never entities, so internal payment fields cannot reach a template.
 */
public interface PlatformPaymentQueryService {

    /** Sort properties a directory page may be ordered by (the web layer maps its sort keys onto these). */
    java.util.Set<String> SORTABLE = java.util.Set.of("initiatedAt", "completedAt", "amount", "status", "transactionCode");

    /**
     * One page of payments matching the criteria. Uses a fixed number of statements whatever the page size: the page,
     * its count when needed, then the page's schools, subscriptions and applications each loaded in one query.
     *
     * @throws IllegalArgumentException when the page is sorted by a property outside {@link #SORTABLE}
     */
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    Page<Row> payments(Criteria criteria, Pageable pageable);

    /** The payment page, or empty when no payment has this id. */
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    Optional<Detail> payment(UUID paymentId);

    /** The school with this code (case-insensitive), for the directory's school filter. */
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    Optional<SchoolRef> school(String schoolCode);
}
