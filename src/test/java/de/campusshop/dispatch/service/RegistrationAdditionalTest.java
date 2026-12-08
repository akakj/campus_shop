package de.campusshop.dispatch.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.campusshop.dispatch.dto.ParcelCharge;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.model.Rating;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.Tariff;
import de.campusshop.dispatch.support.AdditionalTestSupport;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RegistrationAdditionalTest {
    private AdditionalTestSupport f;
    @BeforeEach void setUp() { f = new AdditionalTestSupport(); }
    @AfterEach void tearDown() { f.close(); }

    @Test void roundsEachParcelBeforeSumming() throws Exception {
        when(f.tariffs.findTariff("TINY")).thenReturn(Optional.of(tariff("TINY",
                "0.005", "0")));
        ObjectNode body = f.manifest();
        body.putArray("parcels").addObject().put("tariffCode", "TINY").put(
                "weightKg", 1);
        body.withArray("parcels").addObject().put("tariffCode", "TINY").put(
                "weightKg", 1);
        ShipmentRecord result = register(body);
        assertThat(result.parcels()).extracting(ParcelCharge::charge)
                .containsExactly(new BigDecimal("0.01"), new BigDecimal("0.01"));
        assertThat(result.totalCharge()).isEqualByComparingTo("0.02");
        assertThat(f.shipments.get(result.shipmentRef()).orElseThrow().totalCharge())
                .isEqualByComparingTo("0.02");
    }

    @Test void allUnknownTariffsStillProduceARegisteredShipment() throws Exception {
        ObjectNode body = f.manifest();
        body.withArray("parcels").addObject().put("tariffCode", "UNKNOWN").put(
                "weightKg", 2);
        // Exercise HTTP 201 as well as the service-level fields.
        JsonNode response = f.postCreated(body);
        ShipmentRecord result = f.json.treeToValue(response, ShipmentRecord.class);
        assertThat(result.parcelCount()).isEqualTo(2);
        assertThat(result.totalCharge()).isEqualByComparingTo("0.00");
        assertThat(result.parcels()).hasSize(2);
        assertThat(result.parcels()).extracting(ParcelCharge::parcelNo).containsExactly(1, 2);
        result.parcels().forEach(RegistrationAdditionalTest::assertUnrated);
        assertThat(f.shipments.get(result.shipmentRef())).isPresent();
        assertThat(f.archive.fetch(result.manifestKey())).isPresent();
    }

    @Test void unknownMiddleParcelDoesNotPreventLaterPricing() throws Exception {
        when(f.tariffs.findTariff("KNOWN")).thenReturn(Optional.of(tariff("KNOWN", "1",
                "2")));
        ObjectNode body = f.manifest();
        body.putArray("parcels").addObject().put("tariffCode", "KNOWN").put(
                "weightKg", 1);
        body.withArray("parcels").addObject().put("tariffCode", "UNKNOWN").put(
                "weightKg", 5);
        body.withArray("parcels").addObject().put("tariffCode", "KNOWN").put(
                "weightKg", 2);
        ShipmentRecord result = register(body);
        assertThat(result.parcelCount()).isEqualTo(3);
        assertThat(result.parcels()).extracting(ParcelCharge::parcelNo).containsExactly(1, 2, 3);
        assertThat(result.parcels()).extracting(ParcelCharge::tariffCode)
                .containsExactly("KNOWN", "UNKNOWN", "KNOWN");
        assertThat(result.parcels()).extracting(ParcelCharge::charge)
                .containsExactly(new BigDecimal("3.00"), null, new BigDecimal("5.00"));
        assertThat(result.totalCharge()).isEqualByComparingTo("8.00");
        assertUnrated(result.parcels().get(1));
        assertThat(result.parcels().get(1).weightKg()).isEqualByComparingTo("5");
        verify(f.tariffs, times(2)).findTariff("KNOWN");
    }

    @Test void changedDuplicateDoesNotOverwriteOrCreateRecords() throws Exception {
        ObjectNode original = f.manifest();
        byte[] originalBytes = f.json.writeValueAsBytes(original);
        JsonNode created = f.postCreated(originalBytes);
        String ref = created.get("shipmentRef").asText();
        String key = created.get("manifestKey").asText();
        ShipmentItem before = f.shipments.get(ref).orElseThrow();
        clearInvocations(f.shipments, f.archive, f.tariffs);

        ObjectNode changed = original.deepCopy();
        changed.put("dispatchDate", "2026-12-01");
        ((ObjectNode) changed.get("parcels").get(0)).put("weightKg", 100);
        f.mvc.perform(post("/dispatch/manifests").contentType("application/json")
                        .content(f.json.writeValueAsBytes(changed)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("DUPLICATE_MANIFEST"));
        verify(f.shipments, never()).put(any());
        verifyNoInteractions(f.archive, f.tariffs);
        assertThat(f.shipments.get(ref)).contains(before);
        assertThat(f.shipments.listByCarrier(before.carrierId())).containsExactly(before);
        assertThat(f.archive.fetch(key).orElseThrow()).containsExactly(originalBytes);
    }

    @Test void archiveFailureStopsPricingAndIndexing() throws Exception {
        ObjectNode body = f.manifest();
        doThrow(new IllegalStateException("archive unavailable"))
                .when(f.archive).archive(anyString(), any(byte[].class));
        postFails(body);
        verifyNoInteractions(f.tariffs);
        verify(f.shipments, never()).put(any());
        assertThat(f.shipments.listByCarrier(body.get("carrier").get("carrierId").asText())).isEmpty();
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(f.archive).archive(key.capture(), any(byte[].class));
        assertThat(f.archive.fetch(key.getValue())).isEmpty();
    }

    @Test void indexFailureRemovesActualInMemoryArchiveContent() throws Exception {
        ObjectNode body = f.manifest();
        failIndex();
        postFails(body);
        assertNoResidualRecords(body);
    }

    @Test void transientCleanupFailureStillLeavesNoResidualRecords() throws Exception {
        ObjectNode body = f.manifest();
        failIndex();
        AtomicInteger attempts = new AtomicInteger();
        doAnswer(call -> {
            if (attempts.getAndIncrement() == 0) throw new IllegalStateException("temporary delete failure");
            return call.callRealMethod();
        }).when(f.archive).remove(anyString());
        postFails(body);
        assertNoResidualRecords(body);
    }

    @Test @Tag("contract-gap")
    void persistentCleanupFailureViolatesTheNoResidualRecordRequirement() throws Exception {
        // Requirement test, expected to fail for the uploaded implementation.
        // This deliberately exposes a limitation; no finite retry count guarantees recovery.
        ObjectNode body = f.manifest();
        failIndex();
        doAnswer(call -> { throw new IllegalStateException("delete still unavailable"); })
                .when(f.archive).remove(anyString());
        postFails(body);
        assertNoResidualRecords(body);
    }

    private ShipmentRecord register(ObjectNode body) throws Exception {
        return f.registration.register(f.dto(body), f.json.writeValueAsBytes(body));
    }

    private void failIndex() {
        // Failure happens before committing: ambiguous 'committed but response lost' is out of scope.
        doThrow(new IllegalStateException("index write failed"))
                .when(f.shipments).put(any(ShipmentItem.class));
    }

    private void postFails(ObjectNode body) throws Exception {
        f.mvc.perform(post("/dispatch/manifests").contentType("application/json")
                        .content(f.json.writeValueAsBytes(body)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.errorCode").value("INTERNAL_ERROR"));
    }

    private void assertNoResidualRecords(ObjectNode body) {
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(f.archive).archive(key.capture(), any(byte[].class));
        assertAll("FR1 failure must leave neither record",
                () -> assertThat(f.archive.fetch(key.getValue())).as("orphaned archive object").isEmpty(),
                () -> assertThat(f.shipments.listByCarrier(body.get("carrier").get("carrierId").asText()))
                        .as("residual index items").isEmpty());
    }

    private static void assertUnrated(ParcelCharge parcel) {
        assertThat(parcel.rating()).isEqualTo(Rating.UNRATED);
        assertThat(parcel.serviceName()).isNull();
        assertThat(parcel.baseFee()).isNull();
        assertThat(parcel.pricePerKg()).isNull();
        assertThat(parcel.fuelSurchargeRate()).isNull();
        assertThat(parcel.charge()).isNull();
    }

    private static Tariff tariff(String code, String base, String rate) {
        return new Tariff(code, "Test", new BigDecimal(base),
                new BigDecimal(rate), BigDecimal.ZERO);
    }
}
