package com.urbanmove.acquisitions.domain;

import java.time.LocalDate;
import java.util.Objects;

/** Qué se compra: tipo, modelo, cuántos, cuándo, a qué precio, a quién y dónde entran en servicio. */
public record Purchase(VehicleType vehicleType, String model, int quantity, LocalDate purchaseDate, Money unitPrice,
                       ZoneId initialZone, String supplier) {
    public static final int MAX_QUANTITY = 50;
    public static final int MAX_TEXT = 100;

    public Purchase {
        Objects.requireNonNull(vehicleType, "vehicleType");
        Objects.requireNonNull(purchaseDate, "purchaseDate");
        Objects.requireNonNull(initialZone, "initialZone");
        if (model == null || model.isBlank() || model.length() > MAX_TEXT) {
            throw new InvalidAcquisitionException("model must have between 1 and " + MAX_TEXT + " characters");
        }
        if (quantity < 1 || quantity > MAX_QUANTITY) {
            throw new InvalidAcquisitionException("quantity must be between 1 and " + MAX_QUANTITY);
        }
        if (supplier != null && (supplier.isBlank() || supplier.length() > MAX_TEXT)) {
            throw new InvalidAcquisitionException("supplier must have between 1 and " + MAX_TEXT + " characters");
        }
    }
}
