package com.urbanmove.rides.architecture.model.ride.lifecycle;

import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.ride.pricing.Money;
import java.time.Instant;
import java.util.Optional;

/** Datos calculados al finalizar el viaje: destino, duración, distancia y coste preliminar. */
public record RideCompletion(
        ZoneId destinationZoneId,
        Instant finishedAt,
        long durationSeconds,
        Optional<DistanceKm> distanceKm,
        Money preliminaryCost) {

    public RideCompletion {
        if (durationSeconds < 0L) {
            throw new IllegalArgumentException("durationSeconds must be >= 0");
        }
    }
}
