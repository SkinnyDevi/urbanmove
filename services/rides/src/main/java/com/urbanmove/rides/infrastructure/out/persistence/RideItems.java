package com.urbanmove.rides.infrastructure.out.persistence;

import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.ACTIVE_STATUS_PARTITION;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI1_PK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI1_SK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI2_PK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI2_SK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.PK;

import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.Money;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.Ride;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Mapeo entre ítems DynamoDB de `urbanmove-rides` y el agregado sellado `Ride`. */
public final class RideItems {

    private RideItems() {
    }

    public static Map<String, AttributeValue> toItem(Ride ride) {
        Map<String, AttributeValue> item = new LinkedHashMap<>();
        String rideId = ride.rideId().value();
        String sortKey = RidesTable.rideSortKey(ride.startedAt(), rideId);

        item.put(PK, s(RidesTable.rideKey(rideId)));
        item.put("entityType", s("RIDE"));
        item.put("rideId", s(rideId));
        item.put("vehicleId", s(ride.vehicleId().value()));
        item.put("vehicleType", s(ride.vehicleType().name()));
        item.put("userId", s(ride.userId().value()));
        ride.reservationId().ifPresent(resId -> item.put("reservationId", s(resId.value())));
        item.put("originZoneId", s(ride.originZoneId().value()));
        item.put("startedAt", s(RidesTable.timestamp(ride.startedAt())));
        item.put("version", n(ride.version()));

        // gsi2: todos los viajes por usuario en orden cronológico.
        item.put(GSI2_PK, s(RidesTable.userPartition(ride.userId().value())));
        item.put(GSI2_SK, s(sortKey));

        switch (ride) {
            case Ride.Active ignored -> {
                item.put("status", s("ACTIVE"));
                // gsi1 disperso: solo mientras status == ACTIVE.
                item.put(GSI1_PK, s(ACTIVE_STATUS_PARTITION));
                item.put(GSI1_SK, s(sortKey));
            }
            case Ride.Finished finished -> {
                item.put("status", s("FINISHED"));
                item.put("destinationZoneId", s(finished.destinationZoneId().value()));
                item.put("finishedAt", s(RidesTable.timestamp(finished.finishedAt())));
                item.put("durationSeconds", n(finished.durationSeconds()));
                finished.distanceKm().ifPresent(d -> item.put("distanceKm", n(d.value())));
                item.put("preliminaryCostAmount", n(finished.preliminaryCost().amount()));
                item.put("preliminaryCostCurrency", s(finished.preliminaryCost().currency()));
            }
        }
        return item;
    }

    public static Ride fromItem(Map<String, AttributeValue> item) {
        RideId rideId = new RideId(requiredString(item, "rideId"));
        VehicleId vehicleId = new VehicleId(requiredString(item, "vehicleId"));
        VehicleType vehicleType = VehicleType.valueOf(requiredString(item, "vehicleType"));
        UserId userId = new UserId(requiredString(item, "userId"));
        Optional<ReservationId> reservationId = optionalString(item, "reservationId").map(ReservationId::new);
        ZoneId originZoneId = new ZoneId(requiredString(item, "originZoneId"));
        Instant startedAt = Instant.parse(requiredString(item, "startedAt"));
        long version = requiredLong(item, "version");
        String status = requiredString(item, "status");

        return switch (status) {
            case "ACTIVE" -> new Ride.Active(
                    rideId, vehicleId, vehicleType, userId, reservationId, originZoneId, startedAt, version);
            case "FINISHED" -> new Ride.Finished(
                    rideId,
                    vehicleId,
                    vehicleType,
                    userId,
                    reservationId,
                    originZoneId,
                    new ZoneId(requiredString(item, "destinationZoneId")),
                    startedAt,
                    Instant.parse(requiredString(item, "finishedAt")),
                    requiredLong(item, "durationSeconds"),
                    optionalDecimal(item, "distanceKm").map(DistanceKm::new),
                    new Money(
                            requiredDecimal(item, "preliminaryCostAmount"),
                            requiredString(item, "preliminaryCostCurrency")),
                    version);
            default -> throw new IllegalStateException("Unknown ride status in DynamoDB: " + status);
        };
    }

    public static Map<String, AttributeValue> vehicleRideLockItem(Ride.Active ride) {
        return Map.of(
                PK, s(RidesTable.vehicleRideKey(ride.vehicleId().value())),
                "entityType", s("VEHICLE_RIDE_LOCK"),
                "rideId", s(ride.rideId().value()),
                "userId", s(ride.userId().value()),
                "startedAt", s(RidesTable.timestamp(ride.startedAt())));
    }

    public static Map<String, AttributeValue> userRideLockItem(Ride.Active ride) {
        return Map.of(
                PK, s(RidesTable.userRideKey(ride.userId().value())),
                "entityType", s("USER_RIDE_LOCK"),
                "rideId", s(ride.rideId().value()),
                "vehicleId", s(ride.vehicleId().value()),
                "startedAt", s(RidesTable.timestamp(ride.startedAt())));
    }

    public static AttributeValue s(String value) {
        return AttributeValue.fromS(value);
    }

    public static AttributeValue n(long value) {
        return AttributeValue.fromN(Long.toString(value));
    }

    public static AttributeValue n(BigDecimal value) {
        return AttributeValue.fromN(value.toPlainString());
    }

    public static String requiredString(Map<String, AttributeValue> item, String name) {
        AttributeValue attr = item.get(name);
        if (attr == null || attr.s() == null) {
            throw new IllegalStateException("Missing string attribute '" + name + "' in DynamoDB item");
        }
        return attr.s();
    }

    private static Optional<String> optionalString(Map<String, AttributeValue> item, String name) {
        AttributeValue attr = item.get(name);
        if (attr == null || attr.s() == null || attr.s().isBlank()) {
            return Optional.empty();
        }
        return Optional.of(attr.s());
    }

    private static long requiredLong(Map<String, AttributeValue> item, String name) {
        AttributeValue attr = item.get(name);
        if (attr == null || attr.n() == null) {
            throw new IllegalStateException("Missing numeric attribute '" + name + "' in DynamoDB item");
        }
        return Long.parseLong(attr.n());
    }

    private static BigDecimal requiredDecimal(Map<String, AttributeValue> item, String name) {
        AttributeValue attr = item.get(name);
        if (attr == null || attr.n() == null) {
            throw new IllegalStateException("Missing numeric attribute '" + name + "' in DynamoDB item");
        }
        return new BigDecimal(attr.n());
    }

    private static Optional<BigDecimal> optionalDecimal(Map<String, AttributeValue> item, String name) {
        AttributeValue attr = item.get(name);
        if (attr == null || attr.n() == null || attr.n().isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new BigDecimal(attr.n()));
    }
}
