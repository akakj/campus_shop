package de.campusshop.dispatch.service;

import de.campusshop.dispatch.model.Tariff;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pure unit tests for {@link ChargeCalculator}:
 * {@code (baseFee + pricePerKg × weightKg) × (1 + fuelSurchargeRate)}, rounded {@code HALF_UP} to
 * two decimals.
 */
class ChargeCalculatorTest {

    private final ChargeCalculator calculator = new ChargeCalculator();

    private static Tariff tariff(String baseFee, String pricePerKg, String fuelSurchargeRate) {
        return new Tariff("TRF-TEST", "Test service",
                new BigDecimal(baseFee), new BigDecimal(pricePerKg), new BigDecimal(fuelSurchargeRate));
    }

    @ParameterizedTest(name = "base={0}, perKg={1}, weight={2}kg, fuel={3} -> {4}")
    @CsvSource({
            // base,  perKg, weight, fuel, expected
            "4.50,    1.20,   2.5,    0.10, 8.25",   // (4.50 + 1.20*2.5) * 1.10
            "6.00,    2.00,   0.8,    0.15, 8.74",   // (6.00 + 2.00*0.8) * 1.15
            "5.00,    2.00,   2.00,   0.10, 9.90",   // (5.00 + 2.00*2.00) * 1.10
            "3.00,    0.80,   10,     0.05, 11.55",  // (3.00 + 0.80*10) * 1.05
            "5.00,    2.00,   3.5,    0.00, 12.00",  // no surcharge: 5.00 + 2.00*3.5
            "10.00,   0.00,   3,      0.50, 15.00",  // surcharge applies to the base fee ...
            "0.00,    10.00,  2,      0.50, 30.00"   // ... and to the weight charge
    })
    void appliesTheTariffFormula(String baseFee, String pricePerKg, String weightKg,
                                 String fuelSurchargeRate, String expected) {
        BigDecimal charge = calculator.charge(
                tariff(baseFee, pricePerKg, fuelSurchargeRate), new BigDecimal(weightKg));

        assertThat(charge).isEqualTo(new BigDecimal(expected));
    }

    @Test
    void resultHasExactlyTwoDecimalPlacesWhenInputsHaveNone() {
        BigDecimal charge = calculator.charge(tariff("5", "2", "0"), new BigDecimal("3"));

        assertThat(charge.scale()).isEqualTo(2);
        assertThat(charge).isEqualTo(new BigDecimal("11.00"));
    }

    @Test
    void resultHasExactlyTwoDecimalPlacesWhenInputsHaveManyTrailingZeros() {
        BigDecimal charge = calculator.charge(
                tariff("5.0000", "2.0000", "0.0000"), new BigDecimal("3.000000"));

        assertThat(charge.scale()).isEqualTo(2);
        assertThat(charge).isEqualTo(new BigDecimal("11.00"));
    }

    @Test
    void resultIsReducedToTwoDecimalPlacesWhenInputsHaveMore() {
        // (1.111 + 1.111*1.111) * 1.111 = 2.605651631
        BigDecimal charge = calculator.charge(
                tariff("1.111", "1.111", "0.111"), new BigDecimal("1.111"));

        assertThat(charge.scale()).isEqualTo(2);
        assertThat(charge).isEqualTo(new BigDecimal("2.61"));
    }

    @ParameterizedTest(name = "base={0}, perKg={1}, weight={2}kg, fuel={3} -> {4}")
    @CsvSource({
            // base,  perKg,  weight, fuel, expected
            // exact halves: HALF_UP rounds away from zero, HALF_EVEN / HALF_DOWN would not
            "0.125,   0,      1,      0,    0.13",   // 0.125  (HALF_EVEN -> 0.12)
            "1.005,   0,      1,      0,    1.01",   // 1.005  (HALF_EVEN -> 1.00)
            "2.675,   0,      1,      0,    2.68",   // 2.675
            "2.50,    0,      1,      0.05, 2.63",   // 2.625  (HALF_EVEN -> 2.62)
            "0,       0.025,  5,      0,    0.13",   // 0.125 reached through the weight charge
            "3.00,    1.50,   1.50,   0.10, 5.78",   // 5.775
            // just below / just above the half
            "0.124,   0,      1,      0,    0.12",
            "0.126,   0,      1,      0,    0.13",
            // rounding happens once, on the final result (not on the subtotal)
            "1.004,   0,      1,      0.50, 1.51"    // 1.004 * 1.5 = 1.506 (rounding 1.004 first would give 1.50)
    })
    void roundsHalfUpOnTheFinalResult(String baseFee, String pricePerKg, String weightKg,
                                      String fuelSurchargeRate, String expected) {
        BigDecimal charge = calculator.charge(
                tariff(baseFee, pricePerKg, fuelSurchargeRate), new BigDecimal(weightKg));

        assertThat(charge).isEqualTo(new BigDecimal(expected));
    }
}