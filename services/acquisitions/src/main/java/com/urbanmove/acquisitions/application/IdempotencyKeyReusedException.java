package com.urbanmove.acquisitions.application;

/** La Idempotency-Key ya se usó para otra compra distinta. */
public final class IdempotencyKeyReusedException extends RuntimeException {
    public IdempotencyKeyReusedException(String key) {
        super("Idempotency-Key " + key + " was already used for a different acquisition");
    }
}
