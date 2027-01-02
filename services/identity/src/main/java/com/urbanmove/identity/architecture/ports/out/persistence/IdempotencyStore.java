package com.urbanmove.identity.architecture.ports.out.persistence;

import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import java.util.UUID;

/** Puerto de salida para consultar registros persistidos de `Idempotency-Key`. */
public interface IdempotencyStore {

    Lookup<IdempotencyRecord> find(UUID idempotencyKey);

    /** Operación, huella y cuenta asociada a una clave de idempotencia ya confirmada. */
    record IdempotencyRecord(String operation, String fingerprint, UserId resourceId) {}
}
