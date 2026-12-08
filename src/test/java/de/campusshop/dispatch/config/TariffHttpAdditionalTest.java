package de.campusshop.dispatch.config;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.campusshop.dispatch.client.RestTariffClient;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.Rating;
import de.campusshop.dispatch.service.ChargeCalculator;
import de.campusshop.dispatch.service.ShipmentRegistrationService;
import de.campusshop.dispatch.support.AdditionalTestSupport;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** Real loopback HTTP with the production timeout factory; no Docker or Postman required. */
class TariffHttpAdditionalTest {
    private AdditionalTestSupport f;
    private HttpServer server;
    private ExecutorService workers;
    private final CountDownLatch releaseResponse = new CountDownLatch(1);
    private final AtomicInteger requests = new AtomicInteger();
    private volatile String requestedPath;
    private volatile boolean holdResponse;
    private volatile int responseStatus;
    private volatile String responseBody;

    private static final String VALID = """
            {"tariffCode":"TRF-1","serviceName":"Test","baseFee":1.00,
             "pricePerKg":2.00,"fuelSurchargeRate":0.10,"transitDays":1}
            """;

    @BeforeEach void setUp() throws Exception {
        f = new AdditionalTestSupport();
        responseStatus = 200;
        responseBody = VALID;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        workers = Executors.newCachedThreadPool();
        server.setExecutor(workers);
        server.createContext("/tariffs/", this::respond);
        server.start();
    }

    @AfterEach void tearDown() {
        releaseResponse.countDown();
        if (server != null) server.stop(0);
        if (workers != null) workers.shutdownNow();
        if (f != null) f.close();
    }

    @Test void successfulHttpLookupUsesReturnedTariffValues() throws Exception {
        ShipmentRecord result = registerUsingRealHttp();
        assertThat(result.parcels().getFirst().rating()).isEqualTo(Rating.RATED);
        // (1 + 2*1)*1.10 = 3.30, independent expected value.
        assertThat(result.totalCharge()).isEqualByComparingTo("3.30");
        assertThat(requestedPath).isEqualTo("/tariffs/TRF-1");
        assertThat(requests.get()).isEqualTo(1);
    }

    @ParameterizedTest(name = "FR2: HTTP {0}, response {1}")
    @CsvSource({"404,error", "500,error", "200,malformed", "200,empty"})
    void httpFailuresDoNotAbortRegistration(int status, String kind) throws Exception {
        responseStatus = status;
        responseBody = switch (kind) {
            case "malformed" -> "{broken-json";
            case "empty" -> "";
            default -> "{\"error\":\"unavailable\"}";
        };
        assertUnratedAndPersisted(registerUsingRealHttp());
        assertThat(requests.get()).isEqualTo(1);
    }

    @Test void configuredReadTimeoutLeavesTheParcelUnrated() {
        holdResponse = true;
        // Server withholds a valid response until the client operation has completed.
        // The 3 s guard is test-harness tolerance, NOT a claimed business latency SLA.
        try {
            ShipmentRecord result = assertTimeoutPreemptively(Duration.ofSeconds(3),
                    this::registerUsingRealHttp);
            assertUnratedAndPersisted(result);
            assertThat(requests.get()).as("request reached the server").isEqualTo(1);
        } finally {
            releaseResponse.countDown();
        }
    }

    private ShipmentRecord registerUsingRealHttp() throws Exception {
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        // Same package permits calling the actual package-private @Bean factory.
        RestClient rest = new TariffClientConfig().tariffRestClient(RestClient.builder(),
                new TariffServiceProperties("rest", url, 300));
        ManifestMapper mapper = new ManifestMapper();
        RestTariffClient client = new RestTariffClient(rest, mapper);
        ShipmentRegistrationService service = new ShipmentRegistrationService(
                f.shipments, f.archive, client, new ChargeCalculator(), mapper, f.clock);
        var body = f.manifest();
        return service.register(f.dto(body), f.json.writeValueAsBytes(body));
    }

    private void assertUnratedAndPersisted(ShipmentRecord result) {
        assertThat(result.parcelCount()).isEqualTo(1);
        assertThat(result.parcels()).hasSize(1);
        var parcel = result.parcels().getFirst();
        assertThat(parcel.rating()).isEqualTo(Rating.UNRATED);
        assertThat(parcel.parcelNo()).isEqualTo(1);
        assertThat(parcel.tariffCode()).isEqualTo("TRF-1");
        assertThat(parcel.weightKg()).isEqualByComparingTo("1");
        assertThat(parcel.serviceName()).isNull();
        assertThat(parcel.baseFee()).isNull();
        assertThat(parcel.pricePerKg()).isNull();
        assertThat(parcel.fuelSurchargeRate()).isNull();
        assertThat(parcel.charge()).isNull();
        assertThat(result.totalCharge()).isEqualByComparingTo("0.00");
        assertThat(f.shipments.get(result.shipmentRef())).isPresent();
        assertThat(f.archive.fetch(result.manifestKey())).isPresent();
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            requestedPath = exchange.getRequestURI().getPath();
            requests.incrementAndGet();
            if (holdResponse) {
                try { releaseResponse.await(10, TimeUnit.SECONDS); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); return; }
            }
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) exchange.getResponseBody().write(bytes);
        } catch (IOException ex) {
            // After the deliberate timeout, the disconnected client's socket may reject a response.
            if (!holdResponse) throw ex;
        }
    }
}
