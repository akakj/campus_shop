package de.campusshop.dispatch.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.campusshop.dispatch.dto.DispatchManifest;
import de.campusshop.dispatch.exception.DuplicateManifestException;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.Tariff;
import de.campusshop.dispatch.support.AdditionalTestSupport;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.Objects;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.Mockito.*;

/** LO2 additional tests; uses in-memory storage, not AWS. */
class ConcurrentRegistrationTest {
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
    @Tag("contract-gap")
    void t06ConcurrentDuplicatesMustNotCreateTwoShipments() throws Exception {
        ObjectNode body = f.manifest();
        DispatchManifest manifest = f.dto(body);
        byte[] raw = f.json.writeValueAsBytes(body);
        CyclicBarrier bothChecksCompleted = new CyclicBarrier(2);

        // Each call reads the real current state before waiting. Neither caller
        // can start archiving until both have observed the duplicate-check result.
        doAnswer(call -> {
            boolean exists = (boolean) call.callRealMethod();
            bothChecksCompleted.await(5, TimeUnit.SECONDS);
            return exists;
        }).when(f.shipments).manifestExists(manifest.manifestNo());

        Callable<Boolean> submit = () -> {
            try {
                f.registration.register(manifest, raw);
                return true;
            } catch (DuplicateManifestException expected) {
                return false;
            }
            // Other exceptions propagate through Future.get; they are not
            // treated as evidence of correct duplicate rejection.
        };

        boolean firstAccepted;
        boolean secondAccepted;

        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            try {
                Future<Boolean> first = workers.submit(submit);
                Future<Boolean> second = workers.submit(submit);

                firstAccepted = first.get(10, TimeUnit.SECONDS);
                secondAccepted = second.get(10, TimeUnit.SECONDS);
            } finally {
                workers.shutdownNow();
                assertThat(workers.awaitTermination(5, TimeUnit.SECONDS))
                        .as("registration workers terminated").isTrue();
            }
        }

        verify(f.shipments, times(2)).manifestExists(manifest.manifestNo());
        int accepted = (firstAccepted ? 1 : 0) + (secondAccepted ? 1 : 0);
        Map<String, ShipmentItem> items = indexItems();
        Map<String, byte[]> objects = archiveObjects();

        assertAll("T06: one registration succeeds; the duplicate leaves no extra records",
                () -> assertThat(accepted).as("successful registrations").isEqualTo(1),
                () -> assertThat(items).as("all indexed shipments").hasSize(1),
                () -> assertThat(objects).as("all archived manifests").hasSize(1),
                () -> {
                    assertThat(items).isNotEmpty();
                    assertThat(items.values()).allSatisfy(item -> {
                        assertThat(item.manifestNo()).isEqualTo(manifest.manifestNo());
                        assertThat(item.carrierId()).isEqualTo(manifest.carrier().carrierId());
                        assertThat(item.shipmentRef()).isNotBlank();
                        assertThat(objects).containsKey(item.manifestKey());
                        assertThat(objects.get(item.manifestKey())).containsExactly(raw);
                    });
                    Set<String> linkedKeys = items.values().stream()
                            .map(ShipmentItem::manifestKey)
                            .collect(java.util.stream.Collectors.toSet());
                    assertThat(objects.keySet()).containsExactlyInAnyOrderElementsOf(linkedKeys);
                });
    }

    // Test-only observation of the actual in-memory maps. The production
    // interfaces have no global enumeration/count method. Read after workers
    // finish; these snapshots do not represent live AWS storage.
    @SuppressWarnings("unchecked")
    private Map<String, ShipmentItem> indexItems() {
        return Map.copyOf((Map<String, ShipmentItem>)
                Objects.requireNonNull(
                        ReflectionTestUtils.getField(f.shipments, "items"),
                        "Shipment items map must not be null"
                ));
    }

    @SuppressWarnings("unchecked")
    private Map<String, byte[]> archiveObjects() {
        return Map.copyOf((Map<String, byte[]>)
                Objects.requireNonNull(
                        ReflectionTestUtils.getField(f.archive, "objects"),
                        "Archive objects map must not be null"
                ));
    }
}