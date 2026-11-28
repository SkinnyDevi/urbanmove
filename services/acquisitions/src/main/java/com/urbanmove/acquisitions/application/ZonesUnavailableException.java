package com.urbanmove.acquisitions.application;

/** zones no respondió a tiempo: la compra se puede repetir con la misma Idempotency-Key. */
public final class ZonesUnavailableException extends RuntimeException {
    public ZonesUnavailableException(String message) {
        super(message);
    }
}
