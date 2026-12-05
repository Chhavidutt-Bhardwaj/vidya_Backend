package com.vidya.master.subscription.service;

import com.vidya.common.exception.BusinessException;
import com.vidya.master.subscription.entity.BillingCycle;
import com.vidya.master.subscription.entity.FeatureStatus;
import com.vidya.master.subscription.entity.SubscriptionFeature;
import com.vidya.master.subscription.entity.SubscriptionPlan;
import com.vidya.master.subscription.entity.SubscriptionPlanFeature;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The one price calculation for school subscriptions, used by the quote endpoint, the platform "new subscription"
 * preview and subscription creation, so a quote and the subscription made from it always carry the same amounts.
 *
 * <p><b>Add-ons are not sold yet.</b> A subscription has no place to record purchased add-ons (the school feature
 * override table is a per-school entitlement switch, not a billing line), so {@link #price(SubscriptionPlan, BigDecimal, String)}
 * - the only public entry point - prices the plan alone, and every caller (quote, preview, creation, renewal, plan
 * change) therefore produces the same amount. The add-on arithmetic below is kept, package-private and unit-tested, for
 * when a subscription add-on table is approved.
 *
 * <ul>
 *   <li>The plan version's {@code base_price} is already the price of its billing cycle.</li>
 *   <li>An add-on feature's {@code base_price} is monthly: ×1 monthly, ×3 quarterly, ×12 annual, ×1 one-time.
 *       Add-ons must be ACTIVE catalogue features that the plan does not already include.</li>
 *   <li>The discount is an absolute amount, needs a reason, and cannot exceed the pre-tax subtotal.</li>
 *   <li>GST ({@link #GST_RATE}) is charged on the discounted pre-tax amount; amounts are rounded half-up to paise.</li>
 * </ul>
 */
public final class SubscriptionPricing {

    /** 18% GST, the only tax rate the platform charges. */
    public static final BigDecimal GST_RATE = new BigDecimal("0.18");
    /** numeric(12, 2): ten digits before the decimal point. */
    public static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999.99");
    public static final int MAX_REASON = 500;

    private SubscriptionPricing() {
    }

    /** One priced line: the plan itself, or one add-on. */
    public record Line(String code, String name, String kind, BigDecimal amount, String rule) {
    }

    /** The full price of a subscription period. {@code subtotal - discount = taxable}; {@code taxable + tax = total}. */
    public record Quote(BillingCycle cycle, String currency, BigDecimal planPrice, BigDecimal addonsTotal,
                        BigDecimal subtotal, BigDecimal discount, String discountReason, BigDecimal taxable,
                        BigDecimal taxRate, BigDecimal tax, BigDecimal total, List<Line> lines) {

        /** GST as a percentage (18.00), the form the quote endpoint has always returned. */
        public BigDecimal taxRatePercent() {
            return taxRate.multiply(new BigDecimal("100")).setScale(2, RoundingMode.UNNECESSARY);
        }
    }

    /** Months an add-on's monthly price is charged for in one billing period. */
    public static int addonMonths(BillingCycle cycle) {
        return switch (cycle) {
            case MONTHLY, ONE_TIME -> 1;
            case QUARTERLY -> 3;
            case ANNUAL -> 12;
        };
    }

    /**
     * Prices one billing period of {@code plan} with an optional discount (no add-ons: see the class comment).
     *
     * @throws BusinessException (code {@code SUBSCRIPTION_PRICING}) for a negative discount, a discount above the
     *                           subtotal, or a discount without a reason
     */
    public static Quote price(SubscriptionPlan plan, BigDecimal discount, String discountReason) {
        return price(plan, List.of(), discount, discountReason);
    }

    /**
     * Prices one billing period of {@code plan} with add-ons and discount. Package-private until subscriptions can
     * store add-ons: a quote must never contain a line the subscription cannot carry.
     *
     * @throws BusinessException (code {@code SUBSCRIPTION_PRICING}) for an inactive, unknown-priced or already
     *                           included add-on, a negative discount, a discount above the subtotal, or a discount
     *                           without a reason
     */
    static Quote price(SubscriptionPlan plan, List<SubscriptionFeature> addons, BigDecimal discount,
                              String discountReason) {
        BillingCycle cycle = plan.getBillingCycle();
        BigDecimal planPrice = money(plan.getBasePrice());
        List<Line> lines = new ArrayList<>();
        lines.add(new Line(plan.getPlanCode(), plan.getName(), "BASE_PLAN", planPrice,
                plan.getPlanCode() + " v" + plan.getVersion() + " price for the " + cycle.name() + " cycle"));

        Set<String> included = new HashSet<>();
        if (plan.getFeatures() != null) {
            for (SubscriptionPlanFeature pf : plan.getFeatures()) {
                if (pf.isIncluded() && pf.getFeature() != null) {
                    included.add(pf.getFeature().getFeatureCode());
                }
            }
        }
        BigDecimal addonsTotal = BigDecimal.ZERO.setScale(2);
        Set<String> seen = new HashSet<>();
        int months = addonMonths(cycle);
        for (SubscriptionFeature f : addons == null ? List.<SubscriptionFeature>of() : addons) {
            String code = f.getFeatureCode();
            if (!seen.add(code)) {
                throw invalid("Add-on " + code + " is listed more than once.");
            }
            if (f.getStatus() != FeatureStatus.ACTIVE) {
                throw invalid("Add-on " + code + " is inactive and cannot be sold.");
            }
            if (included.contains(code)) {
                throw invalid("Add-on " + code + " is already included in " + plan.getPlanCode() + " v" + plan.getVersion() + ".");
            }
            if (f.getBasePrice() == null || f.getBasePrice().signum() < 0) {
                throw invalid("Add-on " + code + " has no price.");
            }
            BigDecimal amount = money(f.getBasePrice().multiply(BigDecimal.valueOf(months)));
            addonsTotal = addonsTotal.add(amount);
            lines.add(new Line(code, f.getName(), "ADDON_FEATURE", amount,
                    money(f.getBasePrice()) + " per month × " + months));
        }

        BigDecimal subtotal = planPrice.add(addonsTotal);
        BigDecimal disc = discount == null ? BigDecimal.ZERO.setScale(2) : discount;
        if (disc.signum() < 0) {
            throw invalid("The discount cannot be negative.");
        }
        if (disc.stripTrailingZeros().scale() > 2) {
            throw invalid("The discount can have at most 2 decimal places.");
        }
        disc = money(disc);
        if (disc.compareTo(subtotal) > 0) {
            throw invalid("The discount (" + disc + ") cannot exceed the pre-tax subtotal (" + subtotal + ").");
        }
        String reason = discountReason == null ? null : discountReason.strip();
        if (disc.signum() > 0 && (reason == null || reason.isEmpty())) {
            throw invalid("A discount needs a reason.");
        }
        if (reason != null && reason.length() > MAX_REASON) {
            throw invalid("The discount reason can have at most " + MAX_REASON + " characters.");
        }
        if (disc.signum() == 0) {
            reason = null;
        }
        BigDecimal taxable = subtotal.subtract(disc);
        BigDecimal tax = money(taxable.multiply(GST_RATE));
        BigDecimal total = taxable.add(tax);
        if (total.compareTo(MAX_AMOUNT) > 0) {
            throw invalid("The total is too large.");
        }
        return new Quote(cycle, plan.getCurrency(), planPrice, addonsTotal, subtotal, disc, reason, taxable, GST_RATE,
                tax, total, List.copyOf(lines));
    }

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private static BusinessException invalid(String message) {
        return new BusinessException("SUBSCRIPTION_PRICING", message);
    }
}
