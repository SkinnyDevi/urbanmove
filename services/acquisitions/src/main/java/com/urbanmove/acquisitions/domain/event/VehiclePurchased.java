package com.urbanmove.acquisitions.domain.event;

import com.urbanmove.acquisitions.domain.Money;
import com.urbanmove.acquisitions.domain.VehicleId;
import com.urbanmove.acquisitions.domain.VehicleType;
import com.urbanmove.acquisitions.domain.ZoneId;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

/** Un vehículo nuevo entra en la flota. */
public record VehiclePurchased(VehicleId vehicleId, VehicleType vehicleType, String model, LocalDate purchaseDate,
                               Money purchasePrice, ZoneId initialZone, Instant occurredAt) implements DomainEvent {
    public VehiclePurchased {
        Objects.requireNonNull(vehicleId);
        Objects.requireNonNull(vehicleType);
        Objects.requireNonNull(model);
        Objects.requireNonNull(purchaseDate);
        Objects.requireNonNull(initialZone);
        Objects.requireNonNull(occurredAt);
    }

    @Override
    public String eventType() {
        return "VehiclePurchased";
    }
}
