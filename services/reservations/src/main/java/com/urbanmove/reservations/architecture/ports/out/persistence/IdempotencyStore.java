package com.urbanmove.reservations.architecture.ports.out.persistence;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import java.util.UUID;

/** Puerto de salida para consultar registros persistidos de `Idempotency-Key`. */
public interface IdempotencyStore {

    Lookup<IdempotencyRecord> find(UUID idempotencyKey);

    /** Operación, huella y reserva asociada a una clave de idempotencia ya confirmada. */
    record IdempotencyRecord(String operation, String fingerprint, ReservationId resourceId) {
    }
}
