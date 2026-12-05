package com.vidya.web.app.payments;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.master.payment.dto.PaymentRefundResponse;
import com.vidya.master.payment.dto.PaymentTransactionResponse;
import com.vidya.master.payment.entity.PaymentMethod;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.payment.management.PaymentManagementViews.Criteria;
import com.vidya.master.payment.management.PaymentManagementViews.Detail;
import com.vidya.master.payment.management.PaymentManagementViews.Row;
import com.vidya.master.payment.management.PaymentManagementViews.SchoolRef;
import com.vidya.master.payment.management.PlatformPaymentOperationsService;
import com.vidya.master.payment.management.PlatformPaymentQueryService;
import com.vidya.master.payment.service.PaymentRules;
import com.vidya.master.payment.security.PaymentAccess;
import com.vidya.web.app.access.AccessListQuery;
import com.vidya.web.app.school.SchoolViewHelper;
import com.vidya.web.app.subscriptions.SubscriptionViewHelper;
import com.vidya.web.error.WebPageNotFoundException;
import com.vidya.web.layout.WebPage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Platform payment pages ({@code /app/payments}): a directory of every school's payments and a page per payment.
 *
 * <p>The directory and the payment page are read only (GET, {@link PaymentAccess#PLATFORM_READ}: {@code PAYMENT_READ} on
 * a platform account; the query service checks the same rule again). Query parameters are untrusted: filters are parsed
 * into enums, dates and a school code, sorting uses a fixed map of keys, and page sizes come from a fixed list.
 *
 * <p>The payment page has exactly three operations, each a CSRF-protected POST that redirects back to the page
 * (POST/redirect/GET): confirm a manual payment as received ({@link PaymentAccess#MANUAL_CONFIRM}), cancel an open payment
 * ({@link PaymentAccess#CANCEL}) and refund a successful payment in full ({@link PaymentAccess#PLATFORM_REFUND}). Each is
 * authorized on the handler and again on {@link PlatformPaymentOperationsService}; the payment service re-checks every
 * rule under a row lock. The form carries the status the page showed, so a stale page or a repeated submit changes
 * nothing. Nothing the browser sends decides eligibility; the buttons are only a convenience.
 */
@Slf4j
@Controller
@RequestMapping(PaymentWebController.PATH)
@RequiredArgsConstructor
public class PaymentWebController {

    public static final String PATH = "/app/payments";
    public static final String NAV_KEY = "payments";

    static final LocalDate MIN_DATE = LocalDate.of(2000, 1, 1);
    static final LocalDate MAX_DATE = LocalDate.of(2100, 12, 31);
    private static final Pattern SCHOOL_CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,49}");

    /** Sort key → payment properties; the transaction code breaks ties so the order is stable across pages. */
    static final Map<String, List<String>> SORTS = Map.of(
            "initiated", List.of("initiatedAt", "transactionCode"),
            "completed", List.of("completedAt", "transactionCode"),
            "amount", List.of("amount", "transactionCode"),
            "status", List.of("status", "transactionCode"),
            "code", List.of("transactionCode"));

    private final PlatformPaymentQueryService payments;
    private final PlatformPaymentOperationsService operations;
    private final SchoolViewHelper viewHelper;
    private final SubscriptionViewHelper subscriptionViewHelper;

    @ModelAttribute("vh")
    public SchoolViewHelper vh() {
        return viewHelper;
    }

    @ModelAttribute("sv")
    public SubscriptionViewHelper sv() {
        return subscriptionViewHelper;
    }

    // ============================== directory ==============================

    @GetMapping
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    public String list(@RequestParam(required = false) String q, @RequestParam(required = false) String status,
                       @RequestParam(required = false) String provider, @RequestParam(required = false) String school,
                       @RequestParam(required = false) String from, @RequestParam(required = false) String to,
                       @RequestParam(required = false) String sort, @RequestParam(required = false) String dir,
                       @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
                       Model model) {
        PaymentStatus st = parseEnum(PaymentStatus.class, status);
        PaymentProvider pr = parseEnum(PaymentProvider.class, provider);

        String dateError = null;
        LocalDate fromDate = parseDate(from);
        LocalDate toDate = parseDate(to);
        if ((from != null && !from.isBlank() && fromDate == null) || (to != null && !to.isBlank() && toDate == null)) {
            dateError = "Dates must be valid calendar dates (YYYY-MM-DD) between 2000 and 2100. The invalid date was ignored.";
        }
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            dateError = "The start date was after the end date, so the date filter was ignored.";
            fromDate = null;
            toDate = null;
        }

        String schoolCode = school == null || school.isBlank() ? null : school.strip();
        if (schoolCode != null && !SCHOOL_CODE.matcher(schoolCode).matches()) {
            schoolCode = schoolCode.length() > 50 ? schoolCode.substring(0, 50) : schoolCode;
        }

        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("status", st == null ? null : st.name());
        filters.put("provider", pr == null ? null : pr.name());
        filters.put("school", schoolCode);
        filters.put("from", fromDate == null ? null : fromDate.toString());
        filters.put("to", toDate == null ? null : toDate.toString());
        AccessListQuery query = AccessListQuery.of(PATH, q, filters, SORTS, "initiated", "desc", sort, dir, page, size);

        Page<Row> rows = null;
        SchoolRef schoolFilter = null;
        String schoolError = null;
        try {
            if (schoolCode != null) {
                schoolFilter = SCHOOL_CODE.matcher(schoolCode).matches() ? payments.school(schoolCode).orElse(null) : null;
                if (schoolFilter == null) {
                    schoolError = "No school was found with that code, so no payments are shown.";
                }
            }
            rows = schoolError != null ? Page.empty(query.pageable())
                    : payments.payments(new Criteria(query.q(), st, pr, schoolFilter == null ? null : schoolFilter.id(),
                    fromDate, toDate), query.pageable());
        } catch (DataAccessException ex) {
            log.error("Payment directory could not be loaded", ex);
            rows = null;
        }

        model.addAttribute("query", query);
        model.addAttribute("rows", rows);
        model.addAttribute("schoolFilter", schoolFilter);
        model.addAttribute("schoolError", schoolError);
        model.addAttribute("dateError", dateError);
        model.addAttribute("statuses", PaymentStatus.values());
        model.addAttribute("providers", PaymentProvider.values());
        model.addAttribute("pageSizes", AccessListQuery.SIZES);
        model.addAttribute("page", new WebPage("Platform", "Payments",
                "Every school's payment transactions. Open a payment to confirm, cancel or refund it.",
                NAV_KEY, List.of(new WebPage.Crumb("Payments", null))));
        return "app/payments/list";
    }

    // ============================== payment page ==============================

    /**
     * Operation buttons offered on the payment page: the payment allows the operation and the user holds its permission
     * (the page itself is for platform accounts only). Only decides what is shown; every submit is checked again.
     */
    public record Actions(boolean confirm, boolean cancel, boolean refund) {
        public boolean any() {
            return confirm || cancel || refund;
        }
    }

    @GetMapping("/{id}")
    @PreAuthorize(PaymentAccess.PLATFORM_READ)
    public String payment(@PathVariable String id, Model model, Authentication authentication) {
        UUID paymentId = parseUuid(id);
        if (paymentId == null) {
            throw new WebPageNotFoundException();
        }
        Detail d = payments.payment(paymentId).orElseThrow(WebPageNotFoundException::new);
        boolean settles = holds(authentication, "PAYMENT_MANUAL_CONFIRM");
        model.addAttribute("actions", new Actions(settles && d.eligibility().canConfirm(), settles && d.eligibility().canCancel(),
                holds(authentication, "PAYMENT_REFUND") && d.eligibility().canRefund()));
        model.addAttribute("paymentMethods", PaymentMethod.values());
        model.addAttribute("limits", Map.of("reason", PaymentRules.REASON_MAX, "reference", PaymentRules.REFERENCE_MAX,
                "notes", PaymentRules.NOTES_MAX, "gatewayHours", PaymentRules.GATEWAY_CANCEL_AFTER.toHours()));
        model.addAttribute("d", d);
        model.addAttribute("page", new WebPage("Payments", d.transactionCode(),
                (d.school().name() == null ? "" : d.school().name()) + " · " + viewHelper.money(d.amount(), d.currency()),
                NAV_KEY, List.of(new WebPage.Crumb("Payments", PATH), new WebPage.Crumb(d.transactionCode(), null))));
        return "app/payments/detail";
    }

    // ============================== operations ==============================

    @PostMapping("/{id}/confirm")
    @PreAuthorize(PaymentAccess.MANUAL_CONFIRM)
    public String confirm(@PathVariable String id, @RequestParam(required = false) String expectedStatus,
                          @RequestParam(required = false) String method, @RequestParam(required = false) String reference,
                          @RequestParam(required = false) String notes, RedirectAttributes redirect) {
        UUID paymentId = requireId(id);
        return run(paymentId, redirect, () -> {
            PaymentTransactionResponse r = operations.confirmReceived(paymentId, parseEnum(PaymentStatus.class, expectedStatus),
                    parseEnum(PaymentMethod.class, method), reference, notes);
            return "Payment " + r.getTransactionCode() + " recorded as received."
                    + (r.getOnboardingId() != null ? " Its onboarding application is ready for approval." : "");
        });
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize(PaymentAccess.CANCEL)
    public String cancel(@PathVariable String id, @RequestParam(required = false) String expectedStatus,
                         @RequestParam(required = false) String reason, RedirectAttributes redirect) {
        UUID paymentId = requireId(id);
        return run(paymentId, redirect, () -> {
            PaymentTransactionResponse r = operations.cancel(paymentId, parseEnum(PaymentStatus.class, expectedStatus), reason);
            return "Payment " + r.getTransactionCode() + " cancelled.";
        });
    }

    @PostMapping("/{id}/refund")
    @PreAuthorize(PaymentAccess.PLATFORM_REFUND)
    public String refund(@PathVariable String id, @RequestParam(required = false) String expectedStatus,
                         @RequestParam(required = false) String reason, @RequestParam(required = false) String reference,
                         RedirectAttributes redirect) {
        UUID paymentId = requireId(id);
        return run(paymentId, redirect, () -> {
            PaymentRefundResponse r = operations.refundInFull(paymentId, parseEnum(PaymentStatus.class, expectedStatus),
                    reason, reference);
            return "Refund recorded for payment " + r.getTransactionCode() + " (refund id " + r.getRefundId() + ").";
        });
    }

    /**
     * Runs an operation and turns the expected refusals into a message on the payment page. Authorization failures and
     * programming errors are not caught (403 / error page). Messages never carry internal details.
     */
    private String run(UUID paymentId, RedirectAttributes redirect, Supplier<String> operation) {
        try {
            redirect.addFlashAttribute("flashSuccess", operation.get());
        } catch (ResourceNotFoundException ex) {
            throw new WebPageNotFoundException();
        } catch (InvalidStateTransitionException ex) {
            redirect.addFlashAttribute("flashError", "That is not allowed from the payment's current status. "
                    + "It may already have been done; the page shows the latest state.");
        } catch (BusinessException | DuplicateResourceException ex) {
            String message = ex.getMessage();
            redirect.addFlashAttribute("flashError", message == null || message.isBlank() || message.length() > 300
                    ? "The operation could not be completed." : message);
        } catch (ConcurrencyFailureException ex) {
            log.info("Concurrent change on payment {}: {}", paymentId, ex.getMessage());
            redirect.addFlashAttribute("flashError", "Someone else changed this payment at the same time, so nothing was saved. "
                    + "Check the current state and try again.");
        } catch (DataIntegrityViolationException ex) {
            log.warn("Payment {} operation refused by the database: {}", paymentId, ex.getMessage());
            redirect.addFlashAttribute("flashError", "The operation could not be saved. Reload the page and try again.");
        }
        return "redirect:" + PATH + "/" + paymentId;
    }

    private static UUID requireId(String id) {
        UUID paymentId = parseUuid(id);
        if (paymentId == null) {
            throw new WebPageNotFoundException();
        }
        return paymentId;
    }

    private static boolean holds(Authentication authentication, String authority) {
        return authentication != null && authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).anyMatch(authority::equals);
    }

    // ============================== parsing ==============================

    static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            LocalDate d = LocalDate.parse(value.strip());
            return d.isBefore(MIN_DATE) || d.isAfter(MAX_DATE) ? null : d;
        } catch (DateTimeParseException invalid) {
            return null;
        }
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.strip());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }
}
