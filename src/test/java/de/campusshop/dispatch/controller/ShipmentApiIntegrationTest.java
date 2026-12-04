package de.campusshop.dispatch.controller;

import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Drives the whole API in-process with the {@code inmemory} profile (in-memory S3 and DynamoDB
 * replacements) and simulated tariffs, so no Docker is needed.
 */
@SpringBootTest(properties = "tariff-service.mode=simulation")
@ActiveProfiles("inmemory")
@AutoConfigureMockMvc
class ShipmentApiIntegrationTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ManifestArchive archive;

    @Autowired
    private ShipmentRepository shipments;

    @Test
    void healthIsUp() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    void registerReadListAndDelete() throws Exception{
        String manifestNo = UUID.randomUUID().toString();
        String carrierId = UUID.randomUUID().toString();
        byte[] body = validManifest(manifestNo, carrierId)
                .getBytes(StandardCharsets.UTF_8);

        // Register the manifest.
        String response = mvc.perform(post("/dispatch/manifests")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.shipmentRef").isNotEmpty())
                .andExpect(jsonPath("$.manifestNo").value(manifestNo))
                .andExpect(jsonPath("$.carrierId").value(carrierId))
                .andExpect(jsonPath("$.state").value("REGISTERED"))
                .andExpect(jsonPath("$.parcelCount").value(2))
                .andExpect(jsonPath("$.totalCharge").value(16.99))
                .andExpect(jsonPath("$.parcels.length()").value(2))
                .andExpect(jsonPath("$.parcels[0].parcelNo").value(1))
                .andExpect(jsonPath("$.parcels[0].charge").value(8.25))
                .andExpect(jsonPath("$.parcels[0].rating").value("RATED"))
                .andExpect(jsonPath("$.parcels[1].parcelNo").value(2))
                .andExpect(jsonPath("$.parcels[1].charge").value(8.74))
                .andExpect(jsonPath("$.parcels[1].rating").value("RATED"))
                .andReturn().getResponse().getContentAsString();

        JsonNode registered = objectMapper.readTree(response);
        String shipmentRef = registered.get("shipmentRef").asText();
        String manifestKey = registered.get("manifestKey").asText();

        // Storage check 1: the archive holds the original bytes under the manifest key
        assertThat(manifestKey).isEqualTo("manifests/" + carrierId + "/" + shipmentRef + ".json");
        assertThat(archive.fetch(manifestKey)).hasValueSatisfying(
                stored -> assertThat(stored).isEqualTo(body));

        // Storage check 2: the shipment index holds the expected item
        ShipmentItem expectedItem = new ShipmentItem(
                shipmentRef,
                manifestNo,
                carrierId,
                LocalDate.of(2026, 11, 20),
                Instant.parse(registered.get("registeredAt").asText()),
                ShipmentState.REGISTERED,
                2,
                new BigDecimal("16.99"),
                manifestKey);
        assertThat(shipments.get(shipmentRef)).contains(expectedItem);

        // Read the summary
        mvc.perform(get("/shipments/{ref}", shipmentRef))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shipmentRef").value(shipmentRef))
                .andExpect(jsonPath("$.manifestNo").value(manifestNo))
                .andExpect(jsonPath("$.parcelCount").value(2))
                .andExpect(jsonPath("$.totalCharge").value(16.99))
                .andExpect(jsonPath("$.parcels").doesNotExist());

        // Verify that the original JSON bytes were preserved
        mvc.perform(get("/shipments/{ref}/manifest", shipmentRef))
                .andExpect(status().isOk())
                .andExpect(content().bytes(body));

        // List the carrier's shipments
        mvc.perform(get("/carriers/{id}/shipments", carrierId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].shipmentRef").value(shipmentRef));

        // Delete synchronously: 204 with no response body
        mvc.perform(delete("/shipments/{ref}", shipmentRef))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        // Both stores have been cleaned up: the item is gone from the index and the object from the archive
        assertThat(shipments.get(shipmentRef)).isEmpty();
        assertThat(archive.fetch(manifestKey)).isEmpty();

        // The shipment and its manifest are no longer accessible
        mvc.perform(get("/shipments/{ref}", shipmentRef))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode")
                        .value("SHIPMENT_NOT_FOUND"));

        mvc.perform(get("/shipments/{ref}/manifest", shipmentRef))
                .andExpect(status().isNotFound());

        mvc.perform(get("/carriers/{id}/shipments", carrierId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        mvc.perform(delete("/shipments/{ref}", shipmentRef))
                .andExpect(status().isNotFound());
    }

    @Test
    void invalidManifestsAreRejected() throws Exception {
        ObjectNode valid = (ObjectNode) objectMapper.readTree(
                validManifest(
                        UUID.randomUUID().toString(),
                        UUID.randomUUID().toString()
                )
        );

        ObjectNode missingCarrierId = valid.deepCopy();
        ((ObjectNode) missingCarrierId.get("carrier"))
                .remove("carrierId");

        ObjectNode invalidEmail = valid.deepCopy();
        ((ObjectNode) invalidEmail.get("carrier"))
                .put("contactEmail", "not-an-email");

        ObjectNode emptyParcels = valid.deepCopy();
        emptyParcels.putArray("parcels");

        ObjectNode zeroWeight = valid.deepCopy();
        ((ObjectNode) zeroWeight.get("parcels").get(0))
                .put("weightKg", 0);

        ObjectNode negativeWeight = valid.deepCopy();
        ((ObjectNode) negativeWeight.get("parcels").get(0))
                .put("weightKg", -1);

        for (ObjectNode invalid : List.of(
                missingCarrierId,
                invalidEmail,
                emptyParcels,
                zeroWeight,
                negativeWeight
        )) {
            mvc.perform(post("/dispatch/manifests")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsBytes(invalid)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode")
                            .value("VALIDATION_FAILED"));
        }
    }

    @Test
    void duplicateManifestIsAConflict() throws Exception {
        String carrierId = UUID.randomUUID().toString();
        String body = validManifest(
                UUID.randomUUID().toString(),
                carrierId
        );

        mvc.perform(post("/dispatch/manifests")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated());

        // Submit exactly the same manifestNo again.
        mvc.perform(post("/dispatch/manifests")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode")
                        .value("DUPLICATE_MANIFEST"));

        // The rejected duplicate must not create another shipment.
        mvc.perform(get("/carriers/{id}/shipments", carrierId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
    }

    private String validManifest(String manifestNo, String carrierId) {
        return """
                {
                  "manifestNo": "%s",
                  "carrier": {
                    "carrierId": "%s",
                    "name": "Campus Couriers",
                    "contactEmail": "ops@campus-couriers.example"
                  },
                  "dispatchDate": "2026-11-20",
                  "originWarehouse": "EDI-01",
                  "parcels": [
                    { "tariffCode": "TRF-1", "weightKg": 2.5 },
                    { "tariffCode": "TRF-2", "weightKg": 0.8 }
                  ],
                  "carrierInternalNotes": "must be preserved"
                }
                """.formatted(manifestNo, carrierId);
    }
}