package de.campusshop.dispatch.mapper;

import de.campusshop.dispatch.dto.ParcelCharge;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.dto.ShipmentSummary;
import de.campusshop.dispatch.dto.TariffResponse;
import de.campusshop.dispatch.model.RatedParcel;
import de.campusshop.dispatch.model.Rating;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.model.Tariff;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Pure unit tests for {@link ManifestMapper}; every value is distinct so a swapped field is caught. */
class ManifestMapperTest {

    private final ManifestMapper mapper = new ManifestMapper();

    private final Tariff standard = new Tariff("TRF-1", "Standard",
            new BigDecimal("4.50"), new BigDecimal("1.20"), new BigDecimal("0.10"));
    private final Tariff express = new Tariff("TRF-2", "Express",
            new BigDecimal("6.00"), new BigDecimal("2.00"), new BigDecimal("0.15"));

    private final ShipmentItem item = new ShipmentItem(
            "11111111-2222-3333-4444-555555555555",
            "MAN-001",
            "CARRIER-001",
            LocalDate.of(2026, 11, 20),
            Instant.parse("2026-11-20T09:15:00Z"),
            ShipmentState.REGISTERED,
            3,
            new BigDecimal("16.99"),
            "manifests/CARRIER-001/11111111-2222-3333-4444-555555555555.json");

    private final RatedParcel ratedStandard =
            new RatedParcel(1, "TRF-1", new BigDecimal("2.5"), standard, new BigDecimal("8.25"));
    private final RatedParcel unrated =
            new RatedParcel(2, "TRF-999", new BigDecimal("1.75"), null, null);
    private final RatedParcel ratedExpress =
            new RatedParcel(3, "TRF-2", new BigDecimal("0.8"), express, new BigDecimal("8.74"));

    @Test
    void toTariffCopiesTheCorrectFields() {
        TariffResponse response = new TariffResponse("TRF-1", "Standard",
                new BigDecimal("4.50"), new BigDecimal("1.20"), new BigDecimal("0.10"), 3);

        Tariff tariff = mapper.toTariff(response);

        assertThat(tariff.code()).isEqualTo("TRF-1");
        assertThat(tariff.serviceName()).isEqualTo("Standard");
        assertThat(tariff.baseFee()).isEqualTo(new BigDecimal("4.50"));
        assertThat(tariff.pricePerKg()).isEqualTo(new BigDecimal("1.20"));
        assertThat(tariff.fuelSurchargeRate()).isEqualTo(new BigDecimal("0.10"));
    }

    @Test
    void ratedParcelKeepsTariffDetailsAndCharge() {
        ParcelCharge charge = mapper.toParcelCharge(ratedStandard);

        assertThat(charge.parcelNo()).isEqualTo(1);
        assertThat(charge.tariffCode()).isEqualTo("TRF-1");
        assertThat(charge.serviceName()).isEqualTo("Standard");
        assertThat(charge.weightKg()).isEqualTo(new BigDecimal("2.5"));
        assertThat(charge.baseFee()).isEqualTo(new BigDecimal("4.50"));
        assertThat(charge.pricePerKg()).isEqualTo(new BigDecimal("1.20"));
        assertThat(charge.fuelSurchargeRate()).isEqualTo(new BigDecimal("0.10"));
        assertThat(charge.charge()).isEqualTo(new BigDecimal("8.25"));
        assertThat(charge.rating()).isEqualTo(Rating.RATED);
    }

    @Test
    void unratedParcelHasNullTariffFieldsAndNullCharge() {
        ParcelCharge charge = mapper.toParcelCharge(unrated);

        assertThat(charge.parcelNo()).isEqualTo(2);
        assertThat(charge.tariffCode()).isEqualTo("TRF-999");
        assertThat(charge.weightKg()).isEqualTo(new BigDecimal("1.75"));
        assertThat(charge.rating()).isEqualTo(Rating.UNRATED);
        assertThat(charge.serviceName()).isNull();
        assertThat(charge.baseFee()).isNull();
        assertThat(charge.pricePerKg()).isNull();
        assertThat(charge.fuelSurchargeRate()).isNull();
        assertThat(charge.charge()).isNull();
    }

    @Test
    void toRecordCopiesShipmentFieldsFromTheItem() {
        ShipmentRecord record = mapper.toRecord(item, List.of(ratedStandard, unrated, ratedExpress));

        assertThat(record.shipmentRef()).isEqualTo("11111111-2222-3333-4444-555555555555");
        assertThat(record.manifestNo()).isEqualTo("MAN-001");
        assertThat(record.carrierId()).isEqualTo("CARRIER-001");
        assertThat(record.dispatchDate()).isEqualTo(LocalDate.of(2026, 11, 20));
        assertThat(record.registeredAt()).isEqualTo(Instant.parse("2026-11-20T09:15:00Z"));
        assertThat(record.state()).isEqualTo(ShipmentState.REGISTERED);
        assertThat(record.parcelCount()).isEqualTo(3);
        assertThat(record.totalCharge()).isEqualTo(new BigDecimal("16.99"));
        assertThat(record.manifestKey())
                .isEqualTo("manifests/CARRIER-001/11111111-2222-3333-4444-555555555555.json");
    }

    @Test
    void toRecordPreservesParcelOrderIncludingUnratedParcels() {
        ShipmentRecord record = mapper.toRecord(item, List.of(ratedStandard, unrated, ratedExpress));

        assertThat(record.parcels()).hasSize(3);
        assertThat(record.parcels()).extracting(ParcelCharge::parcelNo).containsExactly(1, 2, 3);
        assertThat(record.parcels()).extracting(ParcelCharge::tariffCode)
                .containsExactly("TRF-1", "TRF-999", "TRF-2");
        assertThat(record.parcels()).extracting(ParcelCharge::rating)
                .containsExactly(Rating.RATED, Rating.UNRATED, Rating.RATED);
        assertThat(record.parcels()).extracting(ParcelCharge::charge)
                .containsExactly(new BigDecimal("8.25"), null, new BigDecimal("8.74"));

        // Each entry is exactly what toParcelCharge produces for that parcel.
        assertThat(record.parcels()).containsExactly(
                mapper.toParcelCharge(ratedStandard),
                mapper.toParcelCharge(unrated),
                mapper.toParcelCharge(ratedExpress));
    }

    @Test
    void toSummaryCopiesShipmentFields() {
        ShipmentSummary summary = mapper.toSummary(item);

        assertThat(summary.shipmentRef()).isEqualTo("11111111-2222-3333-4444-555555555555");
        assertThat(summary.manifestNo()).isEqualTo("MAN-001");
        assertThat(summary.carrierId()).isEqualTo("CARRIER-001");
        assertThat(summary.dispatchDate()).isEqualTo(LocalDate.of(2026, 11, 20));
        assertThat(summary.registeredAt()).isEqualTo(Instant.parse("2026-11-20T09:15:00Z"));
        assertThat(summary.state()).isEqualTo(ShipmentState.REGISTERED);
        assertThat(summary.parcelCount()).isEqualTo(3);
        assertThat(summary.totalCharge()).isEqualTo(new BigDecimal("16.99"));
        assertThat(summary.manifestKey())
                .isEqualTo("manifests/CARRIER-001/11111111-2222-3333-4444-555555555555.json");
    }
}