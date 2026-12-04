package de.campusshop.dispatch.client;

import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.Tariff;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Exercises the real {@link RestTariffClient} (real {@link ManifestMapper}, real Jackson
 * deserialisation) against a mocked HTTP server: {@link MockRestServiceServer} bound to the
 * {@link RestClient.Builder} that builds the client's {@link RestClient}.
 */
class RestTariffClientTest {

    private static final String BASE_URL = "http://tariff.test";

    private MockRestServiceServer server;
    private RestTariffClient client;

    @BeforeEach
    void setUp() {
        // The server must be bound to the builder BEFORE the RestClient is built from it
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        client = new RestTariffClient(builder.build(), new ManifestMapper());
    }

    @Test
    void http200IsMappedToATariff() {
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-1"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {
                          "tariffCode": "TRF-1",
                          "serviceName": "Standard",
                          "baseFee": 4.50,
                          "pricePerKg": 1.20,
                          "fuelSurchargeRate": 0.10,
                          "transitDays": 3
                        }
                        """, MediaType.APPLICATION_JSON));

        Optional<Tariff> result = client.findTariff("TRF-1");

        assertThat(result).isPresent();
        Tariff tariff = result.get();
        assertThat(tariff.code()).isEqualTo("TRF-1");
        assertThat(tariff.serviceName()).isEqualTo("Standard");
        assertThat(tariff.baseFee()).isEqualByComparingTo("4.50");
        assertThat(tariff.pricePerKg()).isEqualByComparingTo("1.20");
        assertThat(tariff.fuelSurchargeRate()).isEqualByComparingTo("0.10");
        server.verify();
    }

    @Test
    void http404ReturnsEmpty() {
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        Optional<Tariff> result = client.findTariff("TRF-999");

        assertThat(result).isEmpty();
        server.verify();
    }

    @Test
    void http500ReturnsEmptyWithoutThrowing() {
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-1"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withServerError());

        assertThatCode(() -> {
            Optional<Tariff> result = client.findTariff("TRF-1");
            assertThat(result).isEmpty();
        }).doesNotThrowAnyException();
        server.verify();
    }

    @Test
    void transportFailureReturnsEmptyWithoutThrowing() {
        // Covers timeouts / connection resets, which surface as an IOException from the HTTP layer
        server.expect(requestTo(BASE_URL + "/tariffs/TRF-1"))
                .andRespond(withException(new IOException("Read timed out")));

        assertThatCode(() -> {
            Optional<Tariff> result = client.findTariff("TRF-1");
            assertThat(result).isEmpty();
        }).doesNotThrowAnyException();
        server.verify();
    }
}