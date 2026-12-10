package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart.ReservationMetrics;
import com.urbanmove.datamartsbuilder.architecture.model.state.ReservationRecord;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

final class ReservationsMartAggregatorTest {

    private static final Instant GENERATED = Instant.parse("2026-11-10T00:00:00Z");

    @Test
    void handlesZeroCreatedZeroConvertedDirectRidesAndUnknownReservationIds() {
        List<TrustedEvent> events = EventOrdering.sort(List.of(
                // Cancellation without reservation in batch -> createdCount=0, rates=0.0, lead=null
                TestEvents.reservationCancelled("c1", "2026-11-09T08:00:00Z", "res-old", "veh-1", "BIKE", "usr-1", "zone-a"),
                // Direct ride (reservationId == null) & unknown reservationId -> both ignored
                TestEvents.rideStarted("s1", "2026-11-09T08:05:00Z", "ride-1", "veh-2", "BIKE", "usr-1", null, "zone-a", "2026-11-09T08:05:00Z"),
                TestEvents.rideStarted("s2", "2026-11-09T08:06:00Z", "ride-2", "veh-3", "BIKE", "usr-1", "res-missing", "zone-a", "2026-11-09T08:06:00Z"),
                // Created reservation in zone-b that is never converted
                TestEvents.vehicleReserved("r2", "2026-11-09T08:10:00Z", "res-b1", "veh-4", "SCOOTER", "usr-2", "zone-b"),
                TestEvents.reservationExpired("e2", "2026-11-09T08:25:00Z", "res-b1", "veh-4", "SCOOTER", "usr-2", "zone-b")));

        List<ReservationsMart> marts = new ReservationsMartAggregator()
                .aggregate(events, new HashMap<>(), GENERATED);

        ReservationMetrics zoneA = metric(marts, PeriodKey.all(), "zone-a", VehicleType.BIKE);
        assertEquals(0, zoneA.createdCount());
        assertEquals(0, zoneA.convertedCount());
        assertEquals(1, zoneA.cancelledCount());
        assertEquals(1, zoneA.unusedCount());
        assertEquals(0.0, zoneA.cancellationRate());
        assertEquals(0.0, zoneA.unusedRate());
        assertNull(zoneA.avgReservationLeadSeconds());

        ReservationMetrics zoneB = metric(marts, PeriodKey.all(), "zone-b", VehicleType.SCOOTER);
        assertEquals(1, zoneB.createdCount());
        assertEquals(0, zoneB.convertedCount());
        assertEquals(1, zoneB.expiredCount());
        assertEquals(1, zoneB.unusedCount());
        assertEquals(1.0, zoneB.expirationRate());
        assertEquals(0.0, zoneB.conversionRate());
        assertNull(zoneB.avgReservationLeadSeconds());
    }

    @Test
    void computesRatesAndLeadTimeFromBothPreSeededAndInBatchReservations() {
        Map<String, ReservationRecord> state = new HashMap<>();
        state.put("res-pre", new ReservationRecord(
                "res-pre",
                new UserId("usr-1"),
                new VehicleId("veh-1"),
                VehicleType.BIKE,
                new ZoneId("zone-a"),
                Instant.parse("2026-11-09T07:50:00Z")));

        List<TrustedEvent> events = EventOrdering.sort(List.of(
                // Converts pre-seeded reservation after 600s
                TestEvents.rideStarted("s-pre", "2026-11-09T08:00:00Z", "ride-pre", "veh-1", "BIKE", "usr-1", "res-pre", "zone-a", "2026-11-09T08:00:00Z"),
                // 4 created in batch: 1 converted (120s), 1 cancelled, 1 expired, 1 still open
                TestEvents.vehicleReserved("r1", "2026-11-09T08:10:00Z", "res-1", "veh-2", "BIKE", "usr-2", "zone-a"),
                TestEvents.rideStarted("s1", "2026-11-09T08:12:00Z", "ride-1", "veh-2", "BIKE", "usr-2", "res-1", "zone-a", "2026-11-09T08:12:00Z"),
                TestEvents.vehicleReserved("r2", "2026-11-09T08:20:00Z", "res-2", "veh-3", "BIKE", "usr-3", "zone-a"),
                TestEvents.reservationCancelled("c2", "2026-11-09T08:25:00Z", "res-2", "veh-3", "BIKE", "usr-3", "zone-a"),
                TestEvents.vehicleReserved("r3", "2026-11-09T08:30:00Z", "res-3", "veh-4", "BIKE", "usr-4", "zone-a"),
                TestEvents.reservationExpired("e3", "2026-11-09T08:45:00Z", "res-3", "veh-4", "BIKE", "usr-4", "zone-a"),
                TestEvents.vehicleReserved("r4", "2026-11-09T08:50:00Z", "res-4", "veh-5", "BIKE", "usr-5", "zone-a")));

        List<ReservationsMart> marts = new ReservationsMartAggregator().aggregate(events, state, GENERATED);
        ReservationMetrics dayA = metric(marts, new PeriodKey(PeriodType.DAY, "2026-11-09"), "zone-a", VehicleType.BIKE);

        assertEquals(4, dayA.createdCount());
        assertEquals(2, dayA.convertedCount());
        assertEquals(1, dayA.cancelledCount());
        assertEquals(1, dayA.expiredCount());
        assertEquals(2, dayA.unusedCount());
        assertEquals(0.25, dayA.expirationRate());
        assertEquals(0.25, dayA.cancellationRate());
        assertEquals(0.5, dayA.unusedRate());
        assertEquals(0.5, dayA.conversionRate());
        assertEquals(360.0, dayA.avgReservationLeadSeconds()); // (600 + 120) / 2
    }

    private static ReservationMetrics metric(
            List<ReservationsMart> marts, PeriodKey periodKey, String zoneId, VehicleType type) {
        return marts.stream()
                .filter(m -> m.periodKey().equals(periodKey))
                .flatMap(m -> m.items().stream())
                .filter(i -> i.zoneId().equals(new ZoneId(zoneId)) && i.vehicleType() == type)
                .findFirst()
                .orElseThrow();
    }
}
