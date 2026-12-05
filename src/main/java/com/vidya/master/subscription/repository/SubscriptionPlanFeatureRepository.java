package com.vidya.master.subscription.repository;

import com.vidya.master.subscription.entity.SubscriptionPlanFeature;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/**
 * Spring Data JPA Repository for {@link SubscriptionPlanFeature} entity.
 */
@Repository
public interface SubscriptionPlanFeatureRepository extends JpaRepository<SubscriptionPlanFeature, UUID> {

    List<SubscriptionPlanFeature> findByPlanId(UUID planId);

    /** Included-feature counts of the given plans: rows of [planId, count]. */
    @org.springframework.data.jpa.repository.Query("SELECT pf.plan.id, COUNT(pf) FROM SubscriptionPlanFeature pf "
            + "WHERE pf.plan.id IN :planIds AND pf.included = true GROUP BY pf.plan.id")
    List<Object[]> countIncludedByPlanIds(@org.springframework.data.repository.query.Param("planIds") java.util.Collection<UUID> planIds);
}
