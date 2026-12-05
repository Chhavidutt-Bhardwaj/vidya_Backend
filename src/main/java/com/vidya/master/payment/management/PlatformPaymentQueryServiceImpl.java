package com.vidya.master.payment.management;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vidya.master.audit.entity.AuditLog;
import com.vidya.master.audit.repository.AuditLogRepository;
import com.vidya.master.onboarding.entity.SchoolOnboarding;
import com.vidya.master.onboarding.repository.SchoolOnboardingRepository;
import com.vidya.master.payment.entity.PaymentProvider;
import com.vidya.master.payment.entity.PaymentStatus;
import com.vidya.master.payment.entity.PaymentTransaction;
import com.vidya.master.payment.management.PaymentManagementViews.Criteria;
import com.vidya.master.payment.management.PaymentManagementViews.Detail;
import com.vidya.master.payment.management.PaymentManagementViews.Eligibility;
import com.vidya.master.payment.management.PaymentManagementViews.HistoryEntry;
import com.vidya.master.payment.management.PaymentManagementViews.OnboardingRef;
import com.vidya.master.payment.management.PaymentManagementViews.Row;
import com.vidya.master.payment.management.PaymentManagementViews.SchoolRef;
import com.vidya.master.payment.management.PaymentManagementViews.SubscriptionRef;
import com.vidya.master.payment.repository.PaymentTransactionRepository;
import com.vidya.master.payment.service.PaymentService;
import com.vidya.master.school.entity.School;
import com.vidya.master.school.repository.SchoolRepository;
import com.vidya.master.subscription.entity.SchoolSubscription;
import com.vidya.master.subscription.repository.SchoolSubscriptionRepository;
import com.vidya.security.repository.PlatformUserRepository;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Read-only platform payment queries. Every method runs in a read-only transaction on the master database and is
 * authorized on {@link PlatformPaymentQueryService}.
 */
@Service
@RequiredArgsConstructor
public class PlatformPaymentQueryServiceImpl implements PlatformPaymentQueryService {

    /** Audit entity type the payment service writes payment changes under. */
    static final String AUDIT_ENTITY = "PAYMENT_TRANSACTION";
    /** Day boundaries of the date filter. */
    static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    private static final Map<String, String> ACTIONS = Map.of("CREATE", "Created", "STATUS_CHANGE", "Status changed",
            "UPDATE", "Event recorded");
    private static final Map<String, String> SOURCES = Map.of(
            "GATEWAY_VERIFY", "Gateway verification", "GATEWAY_WEBHOOK", "Gateway webhook",
            "MANUAL_CONFIRMATION", "Manual confirmation", "SYSTEM_CANCELLATION", "System cancellation",
            "PLATFORM_CANCELLATION", "Platform cancellation", "REFUND", "Refund",
            "IGNORED_GATEWAY_EVENT", "Gateway success not applied");

    private final PaymentTransactionRepository paymentRepository;
    private final SchoolRepository schoolRepository;
    private final SchoolSubscriptionRepository subscriptionRepository;
    private final SchoolOnboardingRepository onboardingRepository;
    private final AuditLogRepository auditLogRepository;
    private final PlatformUserRepository userRepository;
    private final ObjectMapper objectMapper;
    private final PaymentService paymentService;

    // ====================================================================== directory

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Page<Row> payments(Criteria criteria, Pageable pageable) {
        requireSortable(pageable.getSort());
        Page<PaymentTransaction> page = paymentRepository.findAll(search(criteria), pageable);
        List<PaymentTransaction> content = page.getContent();
        Map<UUID, School> schools = byId(ids(content, PaymentTransaction::getSchoolId), schoolRepository::findAllById, School::getId);
        Map<UUID, SchoolSubscription> subscriptions = byId(ids(content, PaymentTransaction::getSubscriptionId),
                subscriptionRepository::findAllById, SchoolSubscription::getId);
        Map<UUID, SchoolOnboarding> onboardings = byId(ids(content, PaymentTransaction::getOnboardingId),
                onboardingRepository::findAllById, SchoolOnboarding::getId);
        return page.map(p -> new Row(p.getId(), p.getTransactionCode(), schoolRef(schools.get(p.getSchoolId()), p.getSchoolId()),
                p.getAmount(), p.getCurrency(), p.getPaymentProvider(), p.getPaymentMethod(),
                PaymentManagementViews.simulated(p.getPaymentProvider()), p.getStatus(), p.getInitiatedAt(), p.getCompletedAt(),
                subscriptionRef(p.getSubscriptionId() == null ? null : subscriptions.get(p.getSubscriptionId()), p.getSubscriptionId()),
                onboardingRef(p.getOnboardingId() == null ? null : onboardings.get(p.getOnboardingId()), p.getOnboardingId())));
    }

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

    // ====================================================================== detail

    @Override
    @Transactional(transactionManager = "masterTransactionManager", readOnly = true)
    public Optional<Detail> payment(UUID paymentId) {
        if (paymentId == null) {
            return Optional.empty();
        }
        Optional<PaymentTransaction> found = paymentRepository.findById(paymentId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        PaymentTransaction p = found.get();
        School school = schoolRepository.findById(p.getSchoolId()).orElse(null);
        SchoolSubscription subscription = p.getSubscriptionId() == null ? null
                : subscriptionRepository.findById(p.getSubscriptionId()).orElse(null);
        SchoolOnboarding onboarding = p.getOnboardingId() == null ? null
                : onboardingRepository.findById(p.getOnboardingId()).orElse(null);
        List<AuditLog> audit = auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(AUDIT_ENTITY, p.getId(),
                PageRequest.of(0, PaymentManagementViews.HISTORY)).getContent();

        UUID confirmedBy = confirmedBy(p);
        Set<UUID> people = new HashSet<>();
        audit.stream().map(AuditLog::getPerformedBy).filter(Objects::nonNull).forEach(people::add);
        if (confirmedBy != null) {
            people.add(confirmedBy);
        }
        Map<UUID, String> names = names(people);

        List<HistoryEntry> history = audit.stream().map(a -> history(a, names)).toList();
        String confirmedByName = confirmedBy == null ? null : names.getOrDefault(confirmedBy, "Unknown user");
        return Optional.of(new Detail(p.getId(), p.getTransactionCode(), p.getStatus(), p.getAmount(), p.getCurrency(),
                p.getPaymentProvider(), p.getPaymentMethod(), PaymentManagementViews.simulated(p.getPaymentProvider()),
                p.getProviderOrderId(), p.getProviderTransactionId(), p.getFailureReason(), p.getInitiatedAt(),
                p.getCompletedAt(), p.getCreatedAt(), p.getUpdatedAt(), schoolRef(school, p.getSchoolId()),
                subscriptionRef(subscription, p.getSubscriptionId()), onboardingRef(onboarding, p.getOnboardingId()),
                confirmedByName, history, eligibility(paymentService.operations(p.getId()))));
    }

    // ====================================================================== query

    private static Specification<PaymentTransaction> search(Criteria c) {
        return (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            if (c != null) {
                if (c.q() != null && !c.q().isBlank()) {
                    String exact = c.q().strip();
                    String like = "%" + exact.toLowerCase(Locale.ROOT)
                            .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
                    Subquery<UUID> schools = query.subquery(UUID.class);
                    Root<School> school = schools.from(School.class);
                    schools.select(school.get("id")).where(cb.or(
                            cb.like(cb.lower(school.get("schoolName")), like, '\\'),
                            cb.like(cb.lower(school.get("schoolCode")), like, '\\')));
                    where.add(cb.or(
                            cb.like(cb.lower(root.get("transactionCode")), like, '\\'),
                            root.get("schoolId").in(schools),
                            cb.equal(root.get("providerTransactionId"), exact),
                            cb.equal(root.get("providerOrderId"), exact)));
                }
                if (c.status() != null) {
                    where.add(cb.equal(root.get("status"), c.status()));
                }
                if (c.provider() != null) {
                    where.add(cb.equal(root.get("paymentProvider"), c.provider()));
                }
                if (c.schoolId() != null) {
                    where.add(cb.equal(root.get("schoolId"), c.schoolId()));
                }
                if (c.from() != null) {
                    where.add(cb.greaterThanOrEqualTo(root.get("initiatedAt"), c.from().atStartOfDay(ZONE).toInstant()));
                }
                if (c.to() != null) {
                    where.add(cb.lessThan(root.get("initiatedAt"), c.to().plusDays(1).atStartOfDay(ZONE).toInstant()));
                }
            }
            return cb.and(where.toArray(Predicate[]::new));
        };
    }

    private static void requireSortable(Sort sort) {
        for (Sort.Order order : sort) {
            if (!SORTABLE.contains(order.getProperty())) {
                throw new IllegalArgumentException("Payments cannot be sorted by " + order.getProperty());
            }
        }
    }

    // ====================================================================== mapping

    private static Set<UUID> ids(Collection<PaymentTransaction> payments, Function<PaymentTransaction, UUID> id) {
        return payments.stream().map(id).filter(Objects::nonNull).collect(Collectors.toSet());
    }

    /** Loads all rows of one kind in a single query (none when there are no ids). */
    private static <T> Map<UUID, T> byId(Set<UUID> ids, Function<Set<UUID>, Iterable<T>> load, Function<T, UUID> id) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, T> found = new HashMap<>();
        load.apply(ids).forEach(t -> found.put(id.apply(t), t));
        return found;
    }

    private static SchoolRef schoolRef(School school, UUID id) {
        return school == null ? new SchoolRef(id, null, "Unknown school", null)
                : new SchoolRef(school.getId(), school.getSchoolCode(), school.getSchoolName(),
                school.getStatus() == null ? null : school.getStatus().name());
    }

    private static SubscriptionRef subscriptionRef(SchoolSubscription s, UUID id) {
        if (id == null) {
            return null;
        }
        return s == null ? new SubscriptionRef(id, null, null, null, null, null, null)
                : new SubscriptionRef(s.getId(), s.getSubscriptionCode(), s.getPlanCode(), s.getPlanVersion(),
                s.getStatus() == null ? null : s.getStatus().name(), s.getFinalAmount(), s.getCurrency());
    }

    private static OnboardingRef onboardingRef(SchoolOnboarding o, UUID id) {
        if (id == null) {
            return null;
        }
        return o == null ? new OnboardingRef(id, null, null)
                : new OnboardingRef(o.getId(), o.getOnboardingCode(), o.getStatus() == null ? null : o.getStatus().name());
    }

    /**
     * The user who confirmed a manual payment. Only this one value is read from the stored callback; the rest of it
     * (notes, gateway payloads, event history) never leaves this method.
     */
    private static UUID confirmedBy(PaymentTransaction p) {
        if (p.getPaymentProvider() != PaymentProvider.MANUAL || p.getRawCallback() == null) {
            return null;
        }
        Object value = p.getRawCallback().get("confirmedBy");
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(String.valueOf(value));
        } catch (IllegalArgumentException notAUser) {
            return null;
        }
    }

    private static Eligibility eligibility(PaymentService.Operations o) {
        return new Eligibility(o.confirmRefusal(), o.cancelRefusal(), o.refundRefusal());
    }

    /** Only the action, status change, source, reason, refund id, actor and time are taken from an audit row. */
    private HistoryEntry history(AuditLog a, Map<UUID, String> names) {
        Map<String, Object> before = readValues(a.getOldValue());
        Map<String, Object> after = readValues(a.getNewValue());
        String source = text(after.get("source"));
        String sourceLabel = source == null ? null
                : "IGNORED_GATEWAY_EVENT".equals(source) && "UNSUPPORTED_EVENT".equals(text(after.get("event")))
                ? "Unsupported gateway event not applied" : SOURCES.getOrDefault(source, source);
        return new HistoryEntry(ACTIONS.getOrDefault(a.getAction(), "Changed"), status(before.get("status")),
                status(after.get("status")), sourceLabel,
                text(after.get("reason")), text(after.get("refundId")),
                a.getPerformedBy() == null ? "System" : names.getOrDefault(a.getPerformedBy(), "Unknown user"),
                a.getCreatedAt());
    }

    private static PaymentStatus status(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return PaymentStatus.valueOf(String.valueOf(value));
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    private static String text(Object value) {
        return value == null || String.valueOf(value).isBlank() ? null : String.valueOf(value);
    }

    private Map<String, Object> readValues(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() { });
        } catch (Exception unreadable) {
            return Map.of();
        }
    }

    private Map<UUID, String> names(Set<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, String> names = new HashMap<>();
        userRepository.findAllById(ids).forEach(u -> names.put(u.getId(), u.getFullName()));
        return names;
    }
}
