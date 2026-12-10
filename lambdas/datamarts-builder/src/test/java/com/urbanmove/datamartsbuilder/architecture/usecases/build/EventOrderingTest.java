package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.EventEnvelope;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class EventOrderingTest {

    @Test
    void sortsByTimestampThenCausalPriorityAcrossAll14OfficialEventsThenEventId() {
        Instant t1 = Instant.parse("2026-11-09T08:00:00.000Z");
        Instant t2 = Instant.parse("2026-11-09T08:00:01.000Z");

        List<TrustedEvent> shuffled = List.of(
                event("evt-retired", t1, "VehicleRetired"),
                event("evt-rel-done", t1, "RelocationOrderCompleted"),
                event("evt-rel-new", t1, "RelocationOrderCreated"),
                event("evt-hotspot", t1, "DemandHotspotDetected"),
                event("evt-return", t1, "VehicleReturnedToService"),
                event("evt-withdraw", t1, "VehicleWithdrawnForMaintenance"),
                event("evt-battery", t1, "VehicleBatteryLow"),
                event("evt-finish", t1, "RideFinished"),
                event("evt-start", t1, "RideStarted"),
                event("evt-expire", t1, "ReservationExpired"),
                event("evt-cancel", t1, "ReservationCancelled"),
                event("evt-reserve-b", t1, "VehicleReserved"),
                event("evt-reserve-a", t1, "VehicleReserved"),
                event("evt-purchase", t1, "VehiclePurchased"),
                event("evt-register", t1, "UserRegistered"),
                event("evt-later", t2, "UserRegistered"));

        List<TrustedEvent> sorted = EventOrdering.sort(shuffled);

        assertEquals(
                List.of(
                        "evt-register",
                        "evt-purchase",
                        "evt-reserve-a",
                        "evt-reserve-b",
                        "evt-cancel",
                        "evt-expire",
                        "evt-start",
                        "evt-finish",
                        "evt-battery",
                        "evt-withdraw",
                        "evt-return",
                        "evt-hotspot",
                        "evt-rel-new",
                        "evt-rel-done",
                        "evt-retired",
                        "evt-later"),
                sorted.stream().map(TrustedEvent::eventId).toList());
    }

    private static TrustedEvent event(String eventId, Instant timestamp, String eventType) {
        return new TrustedEvent(
                new EventEnvelope(
                        eventId,
                        timestamp,
                        "urbanmove.test",
                        eventType,
                        "1.0.0",
                        "corr-" + eventId),
                timestamp,
                false,
                Map.of());
    }
}
