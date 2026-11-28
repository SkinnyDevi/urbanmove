package com.urbanmove.acquisitions.domain;

import static org.junit.jupiter.api.Assertions.*;

import com.urbanmove.acquisitions.domain.event.VehiclePurchased;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Reglas de una compra y un VehiclePurchased por vehículo. */
class AcquisitionTest {
    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");

    private static Purchase purchase(int quantity, LocalDate date) {
        return new Purchase(VehicleType.SCOOTER, "Segway Ninebot Max G30", quantity, date,
                new Money(new BigDecimal("649.00"), Money.EUR), new ZoneId("tafira"), "Segway España");
    }

    private static List<VehicleId> ids(String... values) {
        return java.util.Arrays.stream(values).map(VehicleId::new).toList();
    }

    @Test
    void eachVehicleBoughtProducesItsVehiclePurchased() {
        Acquisition acquisition = Acquisition.register(new AcquisitionId("acq-1"), purchase(2, LocalDate.parse("2026-11-27")),
                ids("veh-a1", "veh-a2"), "usr-admin-1", NOW);

        List<VehiclePurchased> events = acquisition.pullDomainEvents().stream().map(VehiclePurchased.class::cast).toList();
        assertEquals(2, events.size());
        assertEquals(ids("veh-a1", "veh-a2"), events.stream().map(VehiclePurchased::vehicleId).toList());
        assertEquals("tafira", events.get(0).initialZone().value());
        assertEquals(NOW, events.get(0).occurredAt());
        assertTrue(acquisition.pullDomainEvents().isEmpty(), "los eventos se entregan una sola vez");
    }

    @Test
    void aPurchaseDateInTheFutureIsRejected() {
        assertThrows(InvalidAcquisitionException.class, () -> Acquisition.register(new AcquisitionId("acq-1"),
                purchase(1, LocalDate.parse("2026-11-29")), ids("veh-a1"), "usr-admin-1", NOW));
    }

    @Test
    void thereMustBeOneDistinctIdPerVehicle() {
        assertThrows(InvalidAcquisitionException.class, () -> Acquisition.register(new AcquisitionId("acq-1"),
                purchase(2, LocalDate.parse("2026-11-27")), ids("veh-a1"), "usr-admin-1", NOW));
        assertThrows(InvalidAcquisitionException.class, () -> Acquisition.register(new AcquisitionId("acq-1"),
                purchase(2, LocalDate.parse("2026-11-27")), ids("veh-a1", "veh-a1"), "usr-admin-1", NOW));
    }

    @Test
    void thePurchaseIsValidated() {
        LocalDate date = LocalDate.parse("2026-11-27");
        assertThrows(InvalidAcquisitionException.class, () -> purchase(0, date));
        assertThrows(InvalidAcquisitionException.class, () -> purchase(51, date));
        assertThrows(InvalidAcquisitionException.class, () -> new Purchase(VehicleType.BIKE, " ", 1, date, null,
                new ZoneId("tafira"), null));
        assertThrows(IllegalArgumentException.class, () -> new ZoneId("Tafira Alta"));
        assertThrows(IllegalArgumentException.class, () -> new Money(BigDecimal.ONE, "USD"));
    }
}
