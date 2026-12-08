package de.campusshop.dispatch.controller;

import com.fasterxml.jackson.databind.JsonNode;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.support.AdditionalTestSupport;
import org.junit.jupiter.api.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** LO2 additional tests; uses in-memory storage, not AWS. */
class SummaryRetrievalTest {
    private AdditionalTestSupport f;

    @BeforeEach
    void setUp() {
        f = new AdditionalTestSupport();
    }

    @AfterEach
    void tearDown() {
        f.close();
    }

    @Test
    void t10ApiReturnsEveryStoredSummaryFieldEvenWhenArchiveIsMissing() throws Exception {
        String ref = "11111111-2222-4333-8444-555555555555";
        String carrier = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee";
        String key = "manifests/" + carrier + "/" + ref + ".json";
        ShipmentItem expected = new ShipmentItem(ref, "MAN-SUMMARY-01", carrier,
                LocalDate.of(2026, 11, 23), Instant.parse("2026-11-20T07:30:00Z"),
                ShipmentState.REGISTERED, 2, new BigDecimal("17.43"), key);
        // Seed an independent fixture instead of obtaining expectations from
        // the registration response or the mapper under test.
        f.shipments.put(expected);
        f.archive.archive(key, "{\"evidence\":\"original\"}".getBytes(StandardCharsets.UTF_8));

        JsonNode expectedJson = f.json.readTree("""
                {
                  "shipmentRef":"11111111-2222-4333-8444-555555555555",
                  "manifestNo":"MAN-SUMMARY-01",
                  "carrierId":"aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                  "dispatchDate":"2026-11-23",
                  "registeredAt":"2026-11-20T07:30:00Z",
                  "state":"REGISTERED",
                  "parcelCount":2,
                  "totalCharge":17.43,
                  "manifestKey":"manifests/aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee/11111111-2222-4333-8444-555555555555.json"
                }
                """);

        assertSummary(ref, expectedJson);
        f.archive.remove(key);
        assertThat(f.archive.fetch(key)).isEmpty();
        assertSummary(ref, expectedJson);
        assertThat(f.shipments.get(ref)).contains(expected);

        f.mvc.perform(get("/shipments/{ref}/manifest", ref))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("SHIPMENT_NOT_FOUND"));
        f.mvc.perform(get("/shipments/{ref}", "00000000-0000-4000-8000-000000000000"))
                .andExpect(status().isNotFound());
    }

    private void assertSummary(String ref, JsonNode expected) throws Exception {
        byte[] response = f.mvc.perform(get("/shipments/{ref}", ref))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        // Tree equality checks every field and rejects unexpected fields,
        // without depending on JSON object-property ordering.
        assertThat(f.json.readTree(response)).isEqualTo(expected);
    }


}