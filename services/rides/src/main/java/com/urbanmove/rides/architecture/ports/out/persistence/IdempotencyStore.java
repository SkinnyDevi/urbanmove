package com.urbanmove.rides.architecture.ports.out.persistence;

import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.ports.out.Lookup;
import java.util.UUID;

/** Puerto de salida para consultar registros persistidos de `Idempotency-Key`. */
public interface IdempotencyStore {

    Lookup<IdempotencyRecord> find(UUID idempotencyKey);

    /** Operación, huella y reserva asociada a una clave de idempotencia ya confirmada. */
    record IdempotencyRecord(String operation, String fingerprint, RideId resourceId) {
    }
}
