package com.urbanmove.rides.architecture.usecases;

import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.ports.out.persistence.IdempotencyStore;
import java.util.UUID;

/** Petición con clave de idempotencia, operación y huella de su contenido. */
public record IdempotentRequest(UUID key, String operation, String fingerprint) {

    /** La huella es la que se guarda en DynamoDB: los campos de la petición separados por `|`. */
    public static IdempotentRequest of(UUID key, String operation, String... fields) {
        return new IdempotentRequest(key, operation, String.join("|", fields));
    }

    public IdempotencyStore.IdempotencyRecord recordFor(RideId rideId) {
        return new IdempotencyStore.IdempotencyRecord(operation, fingerprint, rideId);
    }
}
