package com.urbanmove.acquisitions.application.port;

import com.urbanmove.acquisitions.domain.AcquisitionId;
import java.util.Objects;

/** Compra ya registrada con una clave de idempotencia y la huella de lo que se pidió. */
public record IdempotencyRecord(String key, String fingerprint, AcquisitionId acquisitionId) {
    public IdempotencyRecord {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(fingerprint, "fingerprint");
        Objects.requireNonNull(acquisitionId, "acquisitionId");
    }
}
