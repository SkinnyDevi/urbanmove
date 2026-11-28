package com.urbanmove.acquisitions.domain;

import com.urbanmove.acquisitions.domain.event.DomainEvent;
import com.urbanmove.acquisitions.domain.event.VehiclePurchased;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Agregado de acquisitions: una compra de vehículos iguales que entran en servicio en una zona. */
public final class Acquisition {
    public record Snapshot(AcquisitionId acquisitionId, Purchase purchase, List<VehicleId> vehicleIds,
                           String registeredBy, Instant registeredAt) {
        public Snapshot {
            vehicleIds = List.copyOf(vehicleIds);
        }
    }

    private final Snapshot data;
    private final List<DomainEvent> events = new ArrayList<>();

    private Acquisition(Snapshot data) {
        Objects.requireNonNull(data.acquisitionId(), "acquisitionId");
        Objects.requireNonNull(data.purchase(), "purchase");
        Objects.requireNonNull(data.registeredBy(), "registeredBy");
        Objects.requireNonNull(data.registeredAt(), "registeredAt");
        if (data.vehicleIds().size() != data.purchase().quantity()
                || new HashSet<>(data.vehicleIds()).size() != data.vehicleIds().size()) {
            throw new InvalidAcquisitionException("there must be one distinct vehicleId per vehicle bought");
        }
        this.data = data;
    }

    public static Acquisition register(AcquisitionId id, Purchase purchase, List<VehicleId> vehicleIds,
                                       String registeredBy, Instant registeredAt) {
        LocalDate today = registeredAt.atZone(ZoneOffset.UTC).toLocalDate();
        if (purchase.purchaseDate().isAfter(today)) {
            throw new InvalidAcquisitionException("purchaseDate cannot be in the future");
        }
        Acquisition acquisition = new Acquisition(new Snapshot(id, purchase, vehicleIds, registeredBy, registeredAt));
        for (VehicleId vehicle : vehicleIds) {
            acquisition.events.add(new VehiclePurchased(vehicle, purchase.vehicleType(), purchase.model(),
                    purchase.purchaseDate(), purchase.unitPrice(), purchase.initialZone(), registeredAt));
        }
        return acquisition;
    }

    public static Acquisition rehydrate(Snapshot snapshot) {
        return new Acquisition(snapshot);
    }

    public List<DomainEvent> pullDomainEvents() {
        List<DomainEvent> pulled = List.copyOf(events);
        events.clear();
        return pulled;
    }

    public Snapshot snapshot() {
        return data;
    }

    public AcquisitionId acquisitionId() {
        return data.acquisitionId();
    }
}
