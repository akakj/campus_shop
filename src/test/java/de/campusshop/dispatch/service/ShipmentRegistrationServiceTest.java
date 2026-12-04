package de.campusshop.dispatch.service;

import de.campusshop.dispatch.client.TariffClient;
import de.campusshop.dispatch.dto.CarrierDto;
import de.campusshop.dispatch.dto.DispatchManifest;
import de.campusshop.dispatch.dto.ParcelDto;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.exception.DuplicateManifestException;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.Rating;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.model.Tariff;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link ShipmentRegistrationService} with <b>mocked</b> repository, archive and
 * tariff client. Cover the success path, the UNRATED path, the duplicate path and the clean-up when
 * the DynamoDB write fails. The mocks are wired for you below.
 */
@ExtendWith(MockitoExtension.class)
class ShipmentRegistrationServiceTest {

    @Mock
    private ShipmentRepository shipments;
    @Mock
    private ManifestArchive archive;
    @Mock
    private TariffClient tariffClient;

    private ShipmentRegistrationService service;

    private final Clock clock = Clock.fixed(Instant.parse("2026-11-20T09:15:00Z"), ZoneOffset.UTC);

    private final Tariff standard = new Tariff("STANDARD", "Standard delivery",
            new BigDecimal("5.00"), new BigDecimal("2.00"), new BigDecimal("0.10"));
    private final Tariff express = new Tariff("EXPRESS", "Express delivery",
            new BigDecimal("3.00"), new BigDecimal("1.50"), new BigDecimal("0.10"));

    private final DispatchManifest manifest = new DispatchManifest(
            "MAN-001", new CarrierDto("CARRIER-001", "Test Carrier", "carrier@example.com"),
            LocalDate.of(2026, 11, 20), "WH-001",
            List.of(new ParcelDto("STANDARD", new BigDecimal("2.00")),
                    new ParcelDto("EXPRESS", new BigDecimal("1.50"))));

    private final byte[] rawManifest = """
            {
              "manifestNo": "MAN-001",
              "carrier": {
                "carrierId": "CARRIER-001",
                "name": "Test Carrier",
                "contactEmail": "carrier@example.com"
              },
              "dispatchDate": "2026-11-20",
              "originWarehouse": "WH-001",
              "parcels": [
                {"tariffCode": "STANDARD", "weightKg": 2.00},
                {"tariffCode": "EXPRESS", "weightKg": 1.50}
              ]
            }
            """.getBytes(StandardCharsets.UTF_8);

    @BeforeEach
    void setUp() {
        service = new ShipmentRegistrationService(shipments, archive, tariffClient, new ChargeCalculator(),
                new ManifestMapper(), clock);
    }

    @Test
    void registersArchivesAndIndexesAShipment() {
        when(tariffClient.findTariff("STANDARD")).thenReturn(Optional.of(standard));
        when(tariffClient.findTariff("EXPRESS")).thenReturn(Optional.of(express));

        ShipmentRecord result = service.register(manifest, rawManifest);

        assertNotNull(result.shipmentRef());
        assertFalse(result.shipmentRef().isBlank());
        assertEquals("MAN-001", result.manifestNo());
        assertEquals("CARRIER-001", result.carrierId());
        assertEquals(manifest.dispatchDate(), result.dispatchDate());
        assertEquals(clock.instant(), result.registeredAt());
        assertEquals(ShipmentState.REGISTERED, result.state());
        assertEquals(2, result.parcelCount());
        assertEquals(2, result.parcels().size());
        assertEquals(new BigDecimal("15.68"), result.totalCharge());
        assertEquals("manifests/CARRIER-001/" + result.shipmentRef() + ".json", result.manifestKey());

        var first = result.parcels().get(0);
        assertEquals(1, first.parcelNo());
        assertEquals("STANDARD", first.tariffCode());
        assertEquals(Rating.RATED, first.rating());
        assertEquals(new BigDecimal("9.90"), first.charge());

        var second = result.parcels().get(1);
        assertEquals(2, second.parcelNo());
        assertEquals("EXPRESS", second.tariffCode());
        assertEquals(Rating.RATED, second.rating());
        assertEquals(new BigDecimal("5.78"), second.charge());

        ArgumentCaptor<ShipmentItem> item = ArgumentCaptor.forClass(ShipmentItem.class);
        ArgumentCaptor<byte[]> bytes = ArgumentCaptor.forClass(byte[].class);
        InOrder order = inOrder(shipments, archive, tariffClient);
        order.verify(shipments).manifestExists("MAN-001");
        order.verify(archive).archive(eq(result.manifestKey()), bytes.capture());
        order.verify(tariffClient).findTariff("STANDARD");
        order.verify(tariffClient).findTariff("EXPRESS");
        order.verify(shipments).put(item.capture());
        assertArrayEquals(rawManifest, bytes.getValue());
        assertEquals(new ShipmentItem(result.shipmentRef(), "MAN-001", "CARRIER-001",
                manifest.dispatchDate(), clock.instant(), ShipmentState.REGISTERED,
                2, new BigDecimal("15.68"), result.manifestKey()), item.getValue());
        verify(archive, never()).remove(anyString());
    }

    @Test
    void unknownTariffLeavesTheParcelUnrated() {
        when(tariffClient.findTariff("STANDARD")).thenReturn(Optional.of(standard));
        when(tariffClient.findTariff("EXPRESS")).thenReturn(Optional.empty());

        ShipmentRecord result = service.register(manifest, rawManifest);

        assertEquals(2, result.parcelCount());
        assertEquals(2, result.parcels().size());
        assertEquals(new BigDecimal("9.90"), result.totalCharge());
        assertEquals(Rating.RATED, result.parcels().get(0).rating());
        assertEquals(new BigDecimal("9.90"), result.parcels().get(0).charge());

        var unrated = result.parcels().get(1);
        assertEquals(2, unrated.parcelNo());
        assertEquals("EXPRESS", unrated.tariffCode());
        assertEquals(new BigDecimal("1.50"), unrated.weightKg());
        assertEquals(Rating.UNRATED, unrated.rating());
        assertNull(unrated.serviceName());
        assertNull(unrated.baseFee());
        assertNull(unrated.pricePerKg());
        assertNull(unrated.fuelSurchargeRate());
        assertNull(unrated.charge());

        ArgumentCaptor<ShipmentItem> item = ArgumentCaptor.forClass(ShipmentItem.class);
        verify(shipments).put(item.capture());
        assertEquals(2, item.getValue().parcelCount());
        assertEquals(new BigDecimal("9.90"), item.getValue().totalCharge());
        verify(archive).archive(eq(result.manifestKey()), aryEq(rawManifest));
        verify(archive, never()).remove(anyString());
    }

    @Test
    void duplicateManifestIsRejectedBeforeAnythingIsWritten() {
        when(shipments.manifestExists("MAN-001")).thenReturn(true);

        assertThrows(DuplicateManifestException.class,
                () -> service.register(manifest, rawManifest));

        verify(shipments).manifestExists("MAN-001");
        verify(shipments, never()).put(any(ShipmentItem.class));
        verifyNoInteractions(archive, tariffClient);
    }

    @Test
    void failedIndexWriteRemovesTheArchivedManifest() {
        when(tariffClient.findTariff("STANDARD")).thenReturn(Optional.of(standard));
        when(tariffClient.findTariff("EXPRESS")).thenReturn(Optional.of(express));
        RuntimeException failure = new RuntimeException("DynamoDB write failed");
        doThrow(failure).when(shipments).put(any(ShipmentItem.class));

        assertThrows(RuntimeException.class, () -> service.register(manifest, rawManifest));

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<ShipmentItem> item = ArgumentCaptor.forClass(ShipmentItem.class);
        InOrder order = inOrder(archive, shipments);
        order.verify(archive).archive(key.capture(), aryEq(rawManifest));
        order.verify(shipments).put(item.capture());
        order.verify(archive).remove(key.getValue());
        assertEquals(item.getValue().manifestKey(), key.getValue());
        assertEquals("manifests/CARRIER-001/" + item.getValue().shipmentRef() + ".json", key.getValue());
    }
}
