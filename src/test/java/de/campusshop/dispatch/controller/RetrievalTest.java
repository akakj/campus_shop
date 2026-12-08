package de.campusshop.dispatch.controller;

import com.fasterxml.jackson.databind.JsonNode;
import de.campusshop.dispatch.support.AdditionalTestSupport;
import org.junit.jupiter.api.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RetrievalTest {
    private AdditionalTestSupport f;
    @BeforeEach void setUp() { f = new AdditionalTestSupport(); }
    @AfterEach void tearDown() { f.close(); }

    @Test void preservesUnicodeUnknownNestedFieldsWhitespaceAndLineEndings() throws Exception {
        String raw = """
                {
                  "manifestNo" : "%s",
                  "carrier" : {"carrierId":"%s", "contactEmail":"ops@example.com"},
                  "dispatchDate" : "2026-11-20",
                  "parcels" : [{"tariffCode":"UNKNOWN", "weightKg":1.000}],
                  "partnerData" : {"note":"café 中文 ✓", "values":[1,2,3]}
                }
                """.formatted(UUID.randomUUID(), UUID.randomUUID()).replace("\n", "\r\n");
        byte[] submitted = raw.getBytes(StandardCharsets.UTF_8);
        JsonNode created = f.postCreated(submitted);
        f.mvc.perform(get("/shipments/{ref}/manifest", created.get("shipmentRef").asText()))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(content().bytes(submitted));
        assertThat(f.archive.fetch(created.get("manifestKey").asText()).orElseThrow())
                .containsExactly(submitted);
    }

    @Test void carrierResultsAreCompleteIsolatedAndSortedIncludingEqualDates() throws Exception {
        String carrier = UUID.randomUUID().toString();
        List<String> expectedRefs = new ArrayList<>();
        for (String date : List.of("2026-11-30", "2026-11-01", "2026-11-15", "2026-11-15")) {
            JsonNode created = f.postCreated(f.manifest(UUID.randomUUID().toString(), carrier, date));
            expectedRefs.add(created.get("shipmentRef").asText());
        }
        f.postCreated(f.manifest()); // Another carrier must be excluded.
        byte[] response = f.mvc.perform(get("/carriers/{id}/shipments", carrier))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        JsonNode result = f.json.readTree(response);
        List<String> refs = new ArrayList<>();
        List<String> dates = new ArrayList<>();
        result.forEach(item -> {
            refs.add(item.get("shipmentRef").asText());
            dates.add(item.get("dispatchDate").asText());
            assertThat(item.get("carrierId").asText()).isEqualTo(carrier);
            assertThat(item.has("parcels")).isFalse();
        });
        assertThat(refs).containsExactlyInAnyOrderElementsOf(expectedRefs);
        assertThat(dates).containsExactly("2026-11-01", "2026-11-15", "2026-11-15", "2026-11-30");
        // No tie ordering is imposed on equal dates.
    }

    @Test void emptyCarrierHasAnEmptyArray() throws Exception {
        f.mvc.perform(get("/carriers/{id}/shipments", UUID.randomUUID()))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
    }

    @Test void unknownShipmentAndManifestAreNotFound() throws Exception {
        String ref = UUID.randomUUID().toString();
        for (String path : List.of("/shipments/" + ref, "/shipments/" + ref + "/manifest")) {
            f.mvc.perform(get(path)).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.errorCode").value("SHIPMENT_NOT_FOUND"));
        }
    }
}
