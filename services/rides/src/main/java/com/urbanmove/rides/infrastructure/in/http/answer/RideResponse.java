package com.urbanmove.rides.infrastructure.in.http.answer;

import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.ActiveRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.FinishedRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.Ride;
import com.urbanmove.rides.architecture.model.ride.pricing.Money;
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
        Map<String, Object> body = commonFields(ride);
        switch (ride) {
            case ActiveRide active -> putActiveFields(body, active);
            case FinishedRide finished -> putFinishedFields(body, finished);
        }
        return body;
    }

    private static Map<String, Object> commonFields(Ride ride) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("rideId", ride.rideId().value());
        body.put("vehicleId", ride.vehicleId().value());
        body.put("vehicleType", ride.vehicleType().name());
        body.put("userId", ride.userId().value());
        body.put("reservationId", ride.reservationId().map(ReservationId::value).orElse(null));
        return body;
    }

    private static void putActiveFields(Map<String, Object> body, ActiveRide active) {
        body.put("status", "ACTIVE");
        body.put("originZoneId", active.originZoneId().value());
        body.put("destinationZoneId", null);
        body.put("startedAt", format(active.startedAt()));
        body.put("finishedAt", null);
        body.put("durationSeconds", null);
        body.put("distanceKm", null);
    }

    private static void putFinishedFields(Map<String, Object> body, FinishedRide finished) {
        body.put("status", "FINISHED");
        body.put("originZoneId", finished.originZoneId().value());
        body.put("destinationZoneId", finished.destinationZoneId().value());
        body.put("startedAt", format(finished.startedAt()));
        body.put("finishedAt", format(finished.finishedAt()));
        body.put("durationSeconds", finished.durationSeconds());
        body.put("distanceKm", finished.distanceKm().map(DistanceKm::value).orElse(null));
        body.put("preliminaryCost", costBody(finished.preliminaryCost()));
    }

    private static Map<String, Object> costBody(Money money) {
        Map<String, Object> cost = new LinkedHashMap<>();
        cost.put("amount", money.amount());
        cost.put("currency", money.currency());
        return cost;
    }

    private static String format(Instant instant) {
        return FIXED_UTC.format(instant);
    }
}
