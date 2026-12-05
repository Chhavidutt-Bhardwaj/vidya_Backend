package com.vidya.master.payment.repository;

import com.vidya.master.payment.entity.PaymentTransaction;
import com.vidya.master.subscription.entity.SchoolSubscription;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.PessimisticLockException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Repository;

import java.util.UUID;

/**
 * Row locks ({@code SELECT ... FOR UPDATE}) taken by the payment service before it changes a payment, inside the caller's
 * master transaction. Each lock also reloads the row, so the checks that follow see the committed state, not an older
 * copy held by the persistence context.
 *
 * <p><b>Lock order</b>, used by every payment path so that two paths cannot wait on each other: the subscription first,
 * then the payment. The onboarding application is written last (by the workflow event handlers). All changes to the
 * payments of one subscription are therefore serialized on the subscription row.
 *
 * <p>A lock is waited for at most {@link #LOCK_TIMEOUT}. A timeout or a deadlock is reported as a concurrent
 * modification ({@link ObjectOptimisticLockingFailureException}): the REST API answers 409 and the pages show a
 * "changed at the same time" message. The whole transaction is rolled back.
 */
@Repository
public class PaymentLocks {

    /** Longest wait for a row lock (PostgreSQL {@code lock_timeout}, for the rest of the transaction). */
    static final String LOCK_TIMEOUT = "5s";

    @PersistenceContext(unitName = "master")
    private EntityManager em;

    /** Locks the subscription row (when the payment has one and it exists) and reloads it. */
    public void subscription(UUID subscriptionId) {
        if (subscriptionId == null) {
            return;
        }
        boundWait();
        try {
            SchoolSubscription subscription = em.find(SchoolSubscription.class, subscriptionId);
            if (subscription != null) {
                em.refresh(subscription, LockModeType.PESSIMISTIC_WRITE);
            }
        } catch (PessimisticLockException | LockTimeoutException | org.hibernate.exception.LockAcquisitionException e) {
            throw new ObjectOptimisticLockingFailureException(SchoolSubscription.class, subscriptionId, e);
        }
    }

    /** Locks the payment row and reloads it: its status after this call is the committed one. */
    public void payment(PaymentTransaction payment) {
        boundWait();
        try {
            em.refresh(payment, LockModeType.PESSIMISTIC_WRITE);
        } catch (PessimisticLockException | LockTimeoutException | org.hibernate.exception.LockAcquisitionException e) {
            throw new ObjectOptimisticLockingFailureException(PaymentTransaction.class, payment.getId(), e);
        }
    }

    private void boundWait() {
        em.createNativeQuery("SELECT set_config('lock_timeout', '" + LOCK_TIMEOUT + "', true)").getSingleResult();
    }
}
