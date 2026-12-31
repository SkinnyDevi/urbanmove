package com.urbanmove.rides.infrastructure.out.persistence.item;

import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.ACTIVE_STATUS_PARTITION;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI1_PK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI1_SK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI2_PK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI2_SK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.PK;

import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.ActiveRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.FinishedRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.Ride;
import com.urbanmove.rides.architecture.model.ride.lifecycle.RideCompletion;
import com.urbanmove.rides.architecture.model.ride.lifecycle.RideDetails;
import com.urbanmove.rides.architecture.model.ride.pricing.Money;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import com.urbanmove.rides.infrastructure.out.persistence.RidesTable;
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
        Map<String, AttributeValue> item = commonAttributes(ride);
        switch (ride) {
            case ActiveRide ignored -> putActiveAttributes(item, ride);
            case FinishedRide finished -> putFinishedAttributes(item, finished);
        }
        return item;
    }

    private static Map<String, AttributeValue> commonAttributes(Ride ride) {
        Map<String, AttributeValue> item = new LinkedHashMap<>();
        String rideId = ride.rideId().value();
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
        item.put(GSI2_SK, s(RidesTable.rideSortKey(ride.startedAt(), rideId)));
        return item;
    }

    /** `gsi1` es disperso: solo lo llevan los viajes activos. */
    private static void putActiveAttributes(Map<String, AttributeValue> item, Ride ride) {
        item.put("status", s("ACTIVE"));
        item.put(GSI1_PK, s(ACTIVE_STATUS_PARTITION));
        item.put(GSI1_SK, s(RidesTable.rideSortKey(ride.startedAt(), ride.rideId().value())));
    }

    private static void putFinishedAttributes(Map<String, AttributeValue> item, FinishedRide finished) {
        item.put("status", s("FINISHED"));
        item.put("destinationZoneId", s(finished.destinationZoneId().value()));
        item.put("finishedAt", s(RidesTable.timestamp(finished.finishedAt())));
        item.put("durationSeconds", n(finished.durationSeconds()));
        finished.distanceKm().ifPresent(d -> item.put("distanceKm", n(d.value())));
        item.put("preliminaryCostAmount", n(finished.preliminaryCost().amount()));
        item.put("preliminaryCostCurrency", s(finished.preliminaryCost().currency()));
    }

    public static Ride fromItem(Map<String, AttributeValue> item) {
        RideDetails details = detailsFrom(item);
        long version = requiredLong(item, "version");
        String status = requiredString(item, "status");

        return switch (status) {
            case "ACTIVE" -> new ActiveRide(details, version);
            case "FINISHED" -> new FinishedRide(details, completionFrom(item), version);
            default -> throw new IllegalStateException("Unknown ride status in DynamoDB: " + status);
        };
    }

    private static RideDetails detailsFrom(Map<String, AttributeValue> item) {
        return new RideDetails(
                new RideId(requiredString(item, "rideId")),
                new VehicleId(requiredString(item, "vehicleId")),
                VehicleType.valueOf(requiredString(item, "vehicleType")),
                new UserId(requiredString(item, "userId")),
                optionalString(item, "reservationId").map(ReservationId::new),
                new ZoneId(requiredString(item, "originZoneId")),
                Instant.parse(requiredString(item, "startedAt")));
    }

    private static RideCompletion completionFrom(Map<String, AttributeValue> item) {
        Money cost = new Money(
                requiredDecimal(item, "preliminaryCostAmount"), requiredString(item, "preliminaryCostCurrency"));
        return new RideCompletion(
                new ZoneId(requiredString(item, "destinationZoneId")),
                Instant.parse(requiredString(item, "finishedAt")),
                requiredLong(item, "durationSeconds"),
                optionalDecimal(item, "distanceKm").map(DistanceKm::new),
                cost);
    }

    public static Map<String, AttributeValue> vehicleRideLockItem(ActiveRide ride) {
        return Map.of(
                PK, s(RidesTable.vehicleRideKey(ride.vehicleId().value())),
                "entityType", s("VEHICLE_RIDE_LOCK"),
                "rideId", s(ride.rideId().value()),
                "userId", s(ride.userId().value()),
                "startedAt", s(RidesTable.timestamp(ride.startedAt())));
    }

    public static Map<String, AttributeValue> userRideLockItem(ActiveRide ride) {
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
