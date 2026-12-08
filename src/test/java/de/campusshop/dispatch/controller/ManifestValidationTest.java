package de.campusshop.dispatch.controller;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.campusshop.dispatch.support.AdditionalTestSupport;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

import java.math.BigDecimal;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ManifestValidationTest {
    private AdditionalTestSupport f;
    @BeforeEach void setUp() { f = new AdditionalTestSupport(); }
    @AfterEach void tearDown() { f.close(); }

    static Stream<Arguments> invalidRequiredFields() {
        return Stream.of("manifestNo", "carrier", "carrierId", "contactEmail",
                        "dispatchDate", "parcels", "tariffCode", "weightKg")
                .flatMap(field -> Stream.of("missing", "null")
                        .map(kind -> Arguments.of(field, kind)));
    }

    @ParameterizedTest(name = "FR1: {0} {1}")
    @MethodSource("invalidRequiredFields")
    void requiredFieldsAreRejectedBeforeAnyDependencyCall(String field, String kind) throws Exception {
        ObjectNode body = f.manifest();
        ObjectNode owner = switch (field) {
            case "carrierId", "contactEmail" -> (ObjectNode) body.get("carrier");
            case "tariffCode", "weightKg" -> (ObjectNode) body.get("parcels").get(0);
            default -> body;
        };
        if (kind.equals("missing")) owner.remove(field); else owner.putNull(field);
        reject(body, "VALIDATION_FAILED");
    }

    static Stream<Arguments> blankStrings() {
        return Stream.of("manifestNo", "carrierId", "contactEmail", "tariffCode")
                .flatMap(field -> Stream.of("", "   ").map(value -> Arguments.of(field, value)));
    }

    @ParameterizedTest(name = "FR1: blank {0}, value=[{1}]")
    @MethodSource("blankStrings")
    void blankStringsAreRejected(String field, String value) throws Exception {
        ObjectNode body = f.manifest();
        ObjectNode owner = switch (field) {
            case "carrierId", "contactEmail" -> (ObjectNode) body.get("carrier");
            case "tariffCode" -> (ObjectNode) body.get("parcels").get(0);
            default -> body;
        };
        owner.put(field, value);
        reject(body, "VALIDATION_FAILED");
    }

    @ParameterizedTest(name = "FR1: invalid weight {0}")
    @ValueSource(strings = {"-0.001", "0"})
    void nonPositiveWeightIsRejected(String weight) throws Exception {
        ObjectNode body = f.manifest();
        ((ObjectNode) body.get("parcels").get(0)).put("weightKg", new BigDecimal(weight));
        reject(body, "VALIDATION_FAILED");
    }

    @Test void smallPositiveWeightIsAccepted() throws Exception {
        ObjectNode body = f.manifest();
        ((ObjectNode) body.get("parcels").get(0)).put("weightKg", new BigDecimal("0.001"));
        assertThat(f.postCreated(body).get("parcelCount").asInt()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"empty-parcels", "null-parcel", "bad-email", "bad-date"})
    void invalidStructuresAreRejected(String variant) throws Exception {
        ObjectNode body = f.manifest();
        switch (variant) {
            case "empty-parcels" -> body.putArray("parcels");
            case "null-parcel" -> body.putArray("parcels").addNull();
            case "bad-email" -> ((ObjectNode) body.get("carrier")).put("contactEmail", "invalid");
            case "bad-date" -> body.put("dispatchDate", "not-a-date");
            default -> throw new AssertionError(variant);
        }
        reject(body, "VALIDATION_FAILED");
    }

    @Test
    void truncatedJsonIsRejectedWithoutWrites() throws Exception {
        String malformedJson = "{\"manifestNo\":";

        f.mvc.perform(post("/dispatch/manifests")
                        .contentType("application/json")
                        .content(malformedJson))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode")
                        .value("MALFORMED_MANIFEST"));

        verifyNoInteractions(f.shipments, f.archive, f.tariffs);
    }

    @Test @Tag("contract-gap")
    void jsonNullMustBeAClientErrorRatherThanAnInternalError() throws Exception {
        // Contract test: the uploaded reader appears to turn this into 500.
        // Do not change the expected status to 500 just to obtain a green test.
        f.mvc.perform(post("/dispatch/manifests").contentType("application/json").content("null"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(f.shipments, f.archive, f.tariffs);
    }

    private void reject(ObjectNode body, String code) throws Exception {
        f.mvc.perform(post("/dispatch/manifests").contentType("application/json")
                        .content(f.json.writeValueAsBytes(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value(code))
                .andExpect(jsonPath("$.path").value("/dispatch/manifests"));
        verifyNoInteractions(f.shipments, f.archive, f.tariffs);
    }
}
