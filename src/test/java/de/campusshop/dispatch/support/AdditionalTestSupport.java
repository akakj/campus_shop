package de.campusshop.dispatch.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.campusshop.dispatch.client.TariffClient;
import de.campusshop.dispatch.controller.*;
import de.campusshop.dispatch.dto.DispatchManifest;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.repository.*;
import de.campusshop.dispatch.service.*;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Fresh in-memory state per test. This is NOT an AWS/LocalStack integration fixture. */
public final class AdditionalTestSupport implements AutoCloseable {
    public final ObjectMapper json = Jackson2ObjectMapperBuilder.json()
            .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build();
    public final InMemoryShipmentRepository shipments = spy(new InMemoryShipmentRepository());
    public final InMemoryManifestArchive archive = spy(new InMemoryManifestArchive());
    public final TariffClient tariffs = mock(TariffClient.class);
    public final Clock clock = Clock.fixed(Instant.parse("2026-11-20T09:15:00Z"), ZoneOffset.UTC);
    private final ValidatorFactory validators = Validation.buildDefaultValidatorFactory();
    public final ShipmentRegistrationService registration;
    public final MockMvc mvc;

    public AdditionalTestSupport() {
        ManifestMapper mapper = new ManifestMapper();
        registration = new ShipmentRegistrationService(shipments, archive, tariffs,
                new ChargeCalculator(), mapper, clock);
        // Unstubbed Mockito Optional-returning methods return Optional.empty().
        mvc = MockMvcBuilders.standaloneSetup(
                new ManifestController(new ManifestReader(json, validators.getValidator()), registration),
                new ShipmentController(new ShipmentQueryService(shipments, archive, mapper)))
                .setControllerAdvice(new ProblemReportAdvice(clock))
                .setMessageConverters(new ByteArrayHttpMessageConverter(),
                        new MappingJackson2HttpMessageConverter(json)).build();
    }

    public ObjectNode manifest() {
        return manifest(UUID.randomUUID().toString(), UUID.randomUUID().toString(), "2026-11-20");
    }

    public ObjectNode manifest(String number, String carrier, String date) {
        ObjectNode body = json.createObjectNode();
        body.put("manifestNo", number);
        body.putObject("carrier").put("carrierId", carrier).put("contactEmail", "ops@example.com");
        body.put("dispatchDate", date);
        body.putArray("parcels").addObject().put("tariffCode", "TRF-1").put("weightKg", 1);
        return body;
    }

    public DispatchManifest dto(ObjectNode body) throws Exception {
        return json.treeToValue(body, DispatchManifest.class);
    }

    public JsonNode postCreated(byte[] body) throws Exception {
        return json.readTree(mvc.perform(post("/dispatch/manifests")
                .contentType("application/json").content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsByteArray());
    }

    public JsonNode postCreated(ObjectNode body) throws Exception {
        return postCreated(json.writeValueAsBytes(body));
    }

    @Override public void close() { validators.close(); }
}
