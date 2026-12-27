package com.urbanmove.rides.infrastructure.in.http;

import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.Ride;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/** Proyección JSON de `Ride` conforme a los esquemas `ActiveRide` y `FinishedRide` de `rides.yaml`. */
public final class RideResponse {

    private static final DateTimeFormatter FIXED_UTC =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private RideResponse() {
    }

    public static Map<String, Object> from(Ride ride) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("rideId", ride.rideId().value());
        body.put("vehicleId", ride.vehicleId().value());
        body.put("vehicleType", ride.vehicleType().name());
        body.put("userId", ride.userId().value());
        body.put("reservationId", ride.reservationId().map(ReservationId::value).orElse(null));

        switch (ride) {
            case Ride.Active active -> {
                body.put("status", "ACTIVE");
                body.put("originZoneId", active.originZoneId().value());
                body.put("destinationZoneId", null);
                body.put("startedAt", format(active.startedAt()));
                body.put("finishedAt", null);
                body.put("durationSeconds", null);
                body.put("distanceKm", null);
            }
            case Ride.Finished finished -> {
                body.put("status", "FINISHED");
                body.put("originZoneId", finished.originZoneId().value());
                body.put("destinationZoneId", finished.destinationZoneId().value());
                body.put("startedAt", format(finished.startedAt()));
                body.put("finishedAt", format(finished.finishedAt()));
                body.put("durationSeconds", finished.durationSeconds());
                body.put("distanceKm", finished.distanceKm().map(DistanceKm::value).orElse(null));
                Map<String, Object> cost = new LinkedHashMap<>();
                cost.put("amount", finished.preliminaryCost().amount());
                cost.put("currency", finished.preliminaryCost().currency());
                body.put("preliminaryCost", cost);
            }
        }
        return body;
    }

    private static String format(Instant instant) {
        return FIXED_UTC.format(instant);
    }
}
