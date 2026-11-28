package com.urbanmove.acquisitions.domain;

/** Los datos de la compra no cumplen las reglas del negocio. */
public final class InvalidAcquisitionException extends RuntimeException {
    public InvalidAcquisitionException(String message) {
        super(message);
    }
}
