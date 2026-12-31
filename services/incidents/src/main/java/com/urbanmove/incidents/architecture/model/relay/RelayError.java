package com.urbanmove.incidents.architecture.model.relay;

/** Último error del relé, recortado al límite de `maintenanceRelayLastError`. */
public record RelayError(String text) {

    private static final int MAX_CODE_POINTS = 500;

    public RelayError {
        if (text.isBlank()) {
            throw new IllegalArgumentException("relay error must not be blank");
        }
        if (text.codePointCount(0, text.length()) > MAX_CODE_POINTS) {
            text = text.substring(0, text.offsetByCodePoints(0, MAX_CODE_POINTS));
        }
    }
}
