package de.campusshop.dispatch.controller;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.model.Tariff;
import de.campusshop.dispatch.support.AdditionalTestSupport;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** LO2 additional tests; uses in-memory storage, not AWS. */
class RegistrationCardinalityTest {
    private AdditionalTestSupport f;

    @BeforeEach
    void setUp() {
        f = new AdditionalTestSupport();
        when(f.tariffs.findTariff("TRF-1")).thenReturn(Optional.of(
                new Tariff("TRF-1", "Test", new BigDecimal("1.00"),
                        new BigDecimal("2.00"), new BigDecimal("0.10"))));
    }

    @AfterEach
    void tearDown() {
        f.close();
    }

    @Test
    void t01EachRegistrationCreatesExactlyOnePairWithADistinctReference() throws Exception {
        assertThat(indexItems()).isEmpty();
        assertThat(archiveObjects()).isEmpty();

        String carrier = UUID.randomUUID().toString();
        ObjectNode firstBody = f.manifest(UUID.randomUUID().toString(), carrier, "2026-11-20");
        byte[] firstBytes = f.json.writeValueAsBytes(firstBody);
        ShipmentRecord first = f.json.treeToValue(f.postCreated(firstBytes), ShipmentRecord.class);

        // Inspect all stored keys, including records outside this carrier.
        assertThat(indexItems()).containsOnlyKeys(first.shipmentRef());
        assertThat(archiveObjects()).containsOnlyKeys(first.manifestKey());
        assertRegisteredPair(firstBody, firstBytes, first);

        ObjectNode secondBody = f.manifest(UUID.randomUUID().toString(), carrier, "2026-11-21");
        byte[] secondBytes = f.json.writeValueAsBytes(secondBody);
        ShipmentRecord second = f.json.treeToValue(f.postCreated(secondBytes), ShipmentRecord.class);

        assertThat(second.shipmentRef()).isNotEqualTo(first.shipmentRef());
        assertThat(second.manifestKey()).isNotEqualTo(first.manifestKey());
        assertThat(indexItems()).containsOnlyKeys(first.shipmentRef(), second.shipmentRef());
        assertThat(archiveObjects()).containsOnlyKeys(first.manifestKey(), second.manifestKey());
        assertRegisteredPair(firstBody, firstBytes, first);
        assertRegisteredPair(secondBody, secondBytes, second);
    }

    private void assertRegisteredPair(ObjectNode body, byte[] bytes, ShipmentRecord response) {
        assertThat(response.shipmentRef()).isNotBlank();
        String carrier = body.get("carrier").get("carrierId").asText();
        String key = "manifests/" + carrier + "/" + response.shipmentRef() + ".json";
        ShipmentItem expected = new ShipmentItem(response.shipmentRef(),
                body.get("manifestNo").asText(), carrier,
                LocalDate.parse(body.get("dispatchDate").asText()), f.clock.instant(),
                ShipmentState.REGISTERED, 1, new BigDecimal("3.30"), key);

        assertThat(f.shipments.get(response.shipmentRef())).contains(expected);
        assertThat(response.manifestNo()).isEqualTo(expected.manifestNo());
        assertThat(response.carrierId()).isEqualTo(expected.carrierId());
        assertThat(response.dispatchDate()).isEqualTo(expected.dispatchDate());
        assertThat(response.registeredAt()).isEqualTo(expected.registeredAt());
        assertThat(response.state()).isEqualTo(expected.state());
        assertThat(response.parcelCount()).isEqualTo(expected.parcelCount());
        assertThat(response.totalCharge()).isEqualByComparingTo(expected.totalCharge());
        assertThat(response.manifestKey()).isEqualTo(key);
        assertThat(f.archive.fetch(key).orElseThrow()).containsExactly(bytes);
    }

    // Test-only observation of the actual in-memory maps. The production
    // interfaces have no global enumeration/count method. Read after workers
    // finish; these snapshots do not represent live AWS storage.
    @SuppressWarnings("unchecked")
    private Map<String, ShipmentItem> indexItems() {
        return Map.copyOf((Map<String, ShipmentItem>)
                ReflectionTestUtils.getField(f.shipments, "items"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, byte[]> archiveObjects() {
        return Map.copyOf((Map<String, byte[]>)
                ReflectionTestUtils.getField(f.archive, "objects"));
    }
}