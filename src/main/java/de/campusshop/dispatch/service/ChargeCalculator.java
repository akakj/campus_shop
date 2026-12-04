package de.campusshop.dispatch.service;

import de.campusshop.dispatch.model.Tariff;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Prices one parcel: {@code (baseFee + pricePerKg × weightKg) × (1 + fuelSurchargeRate)}, rounded
 * half-up to two decimals.
 *
 * <p> Student: implement {@link #charge} — see CW2 spec §3.3.
 */
@Component
public class ChargeCalculator {

    public BigDecimal charge(Tariff tariff, BigDecimal weightKg) {

        // 1. Multiply the price per kg by the weight
        BigDecimal weightCharge = tariff.pricePerKg().multiply(weightKg);

        // 2. Add the base fee
        BigDecimal subtotal = weightCharge.add(tariff.baseFee());

        // 3. Apply the fuel surcharge
        BigDecimal surchargeMultiplier =
                BigDecimal.ONE.add(tariff.fuelSurchargeRate());
        BigDecimal total = subtotal.multiply(surchargeMultiplier);

        // 4. Round the final result to two decimal places
        return total.setScale(2, RoundingMode.HALF_UP);
    }
}
