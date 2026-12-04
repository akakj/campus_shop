package de.campusshop.dispatch.service;

import de.campusshop.dispatch.client.TariffClient;
import de.campusshop.dispatch.dto.DispatchManifest;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;
import de.campusshop.dispatch.dto.ParcelDto;
import de.campusshop.dispatch.exception.DuplicateManifestException;
import de.campusshop.dispatch.model.RatedParcel;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.model.Tariff;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Registers a validated manifest. Dependencies are wired for you through constructor injection.
 *
 * <p> Student implement {@link #register} in the order of CW2 spec §4.0 — duplicate check,
 * archive in S3, price every parcel, index in DynamoDB, and remove the archived object again if the
 * DynamoDB write fails.
 */
@Service
public class ShipmentRegistrationService {

    private static final Logger log = LoggerFactory.getLogger(ShipmentRegistrationService.class);

    private final ShipmentRepository shipments;
    private final ManifestArchive archive;
    private final TariffClient tariffClient;
    private final ChargeCalculator calculator;
    private final ManifestMapper mapper;
    private final Clock clock;

    public ShipmentRegistrationService(ShipmentRepository shipments, ManifestArchive archive, TariffClient tariffClient,
                                       ChargeCalculator calculator, ManifestMapper mapper, Clock clock) {
        this.shipments = shipments;
        this.archive = archive;
        this.tariffClient = tariffClient;
        this.calculator = calculator;
        this.mapper = mapper;
        this.clock = clock;
    }

    /**
     * @param manifest    the parsed and validated manifest
     * @param rawManifest the request body exactly as received; this is what goes to S3
     */
    public ShipmentRecord register(DispatchManifest manifest, byte[] rawManifest) {

        // Reject an existing manifest before writing anything
        if (shipments.manifestExists(manifest.manifestNo())) {
            throw new DuplicateManifestException(manifest.manifestNo());
        }

        // Generate the shipment reference and put the raw manifest to S3
        String shipmentRef = UUID.randomUUID().toString();
        String carrierId = manifest.carrier().carrierId();

        String manifestKey =
                "manifests/" + carrierId + "/" + shipmentRef + ".json";

        archive.archive(manifestKey, rawManifest);

        ShipmentItem item;
        List<RatedParcel> ratedParcels = new ArrayList<>();

        try {
            // Price every parcel, preserving its original order.
            BigDecimal totalCharge = new BigDecimal("0.00");
            int parcelNo = 1;

            for (ParcelDto parcel : manifest.parcels()) {
                Tariff tariff = tariffClient.findTariff(parcel.tariffCode())
                        .orElse(null);

                BigDecimal charge = null;

                if (tariff != null) {
                    charge = calculator.charge(tariff, parcel.weightKg());
                    totalCharge = totalCharge.add(charge);
                } else {
                    log.warn(
                            "Parcel left UNRATED because no tariff is available: shipmentRef={}, manifestNo={}, " +
                                    "parcelNo={}, tariffCode={}",
                            shipmentRef, manifest.manifestNo(), parcelNo, parcel.tariffCode()
                    );
                }

                ratedParcels.add(new RatedParcel(
                        parcelNo,
                        parcel.tariffCode(),
                        parcel.weightKg(),
                        tariff,
                        charge
                ));

                parcelNo++;
            }

            // Store the shipment summary in DynamoDB.
            item = new ShipmentItem(
                    shipmentRef,
                    manifest.manifestNo(),
                    carrierId,
                    manifest.dispatchDate(),
                    clock.instant(),
                    ShipmentState.REGISTERED,
                    ratedParcels.size(),
                    totalCharge,
                    manifestKey
            );

            shipments.put(item);
            log.info(
                    "Shipment registered successfully: shipmentRef={}, manifestNo={}",
                    shipmentRef, manifest.manifestNo()
            );

        } catch (RuntimeException ex) {
            // The spec does not specify how to handle a failed attempt to remove rawManifest from S3
            // So I just try 3 more times and print an error
            // The rawManifest woudl still be in S3 if there is a problem with S3
            boolean removed = false;

            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    archive.remove(manifestKey);
                    removed = true;
                    log.info(
                            "Archived manifest removed after registration failure: shipmentRef={}, " +
                                    "manifestNo={}, manifestKey={}",
                            shipmentRef, manifest.manifestNo(), manifestKey
                    );
                    break;
                } catch (RuntimeException cleanupEx) {
                    ex.addSuppressed(cleanupEx);

                    log.warn(
                            "Cleanup attempt {} failed: shipmentRef={}, manifestNo={}, manifestKey={}",
                            attempt, shipmentRef, manifest.manifestNo(), manifestKey, cleanupEx
                    );
                }
            }

            if (!removed) {
                log.error(
                        "Cleanup failed after 3 attempts; orphaned manifest may remain: shipmentRef={}, " +
                                "manifestNo={}, manifestKey={}",
                        shipmentRef, manifest.manifestNo(), manifestKey
                );
            }

            throw ex;
        }

        return mapper.toRecord(item, ratedParcels);
    }
}
