package com.urbanmove.acquisitions.application;

import com.urbanmove.acquisitions.domain.Purchase;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/** Datos validados de POST /acquisitions, con quién la pide y su JWT para consultar zones. */
public record RegisterAcquisitionCommand(String idempotencyKey, String correlationId, String bearer, Purchase purchase,
                                         String registeredBy) {
    public RegisterAcquisitionCommand {
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(purchase, "purchase");
        Objects.requireNonNull(registeredBy, "registeredBy");
    }

    String fingerprint() {
        String canonical = String.join("|", purchase.vehicleType().name(), purchase.model(),
                Integer.toString(purchase.quantity()), purchase.purchaseDate().toString(),
                purchase.unitPrice() == null ? "" : purchase.unitPrice().amount().stripTrailingZeros().toPlainString(),
                purchase.initialZone().value(), purchase.supplier() == null ? "" : purchase.supplier());
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return "REGISTER:" + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
