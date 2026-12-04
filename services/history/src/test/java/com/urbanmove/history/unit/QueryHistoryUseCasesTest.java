package com.urbanmove.history.unit;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.urbanmove.history.application.GetUserHistoryUseCase;
import com.urbanmove.history.application.GetVehicleHistoryUseCase;
import com.urbanmove.history.application.HistoryNotFoundException;
import com.urbanmove.history.application.IncomingHistoryEvent;
import com.urbanmove.history.application.ListHistoryEventsUseCase;
import com.urbanmove.history.application.RecordHistoryEventUseCase;
import com.urbanmove.history.application.port.HistoryPage;
import com.urbanmove.history.application.port.HistoryQuery;
import com.urbanmove.history.domain.HistoryEvent;
import com.urbanmove.history.domain.HistoryEventType;
import com.urbanmove.history.domain.UserId;
import com.urbanmove.history.domain.VehicleId;
import com.urbanmove.history.domain.ZoneId;
import com.urbanmove.history.domain.ZoneRef;

/** Casos de uso de consulta de historial: filtros, orden inverso, paginación y 404 vs página vacía. */
class QueryHistoryUseCasesTest {
    private static final Instant T1 = Instant.parse("2026-11-15T10:00:00.000Z");
    private static final Instant T2 = Instant.parse("2026-11-15T10:05:00.000Z");
    private static final Instant T3 = Instant.parse("2026-11-15T10:10:00.000Z");
    private static final Instant T4 = Instant.parse("2026-11-15T10:15:00.000Z");

    private static final VehicleId VEH_1 = new VehicleId("veh-0001");
    private static final VehicleId VEH_2 = new VehicleId("veh-0002");
    private static final UserId USER_1 = new UserId("usr-0001");
    private static final UserId USER_2 = new UserId("usr-0002");
    private static final ZoneId TAFIRA = new ZoneId("tafira");
    private static final ZoneId TRIANA = new ZoneId("triana");

    private InMemoryHistoryStore store;
    private RecordHistoryEventUseCase record;
    private ListHistoryEventsUseCase listEvents;
    private GetVehicleHistoryUseCase getVehicleHistory;
    private GetUserHistoryUseCase getUserHistory;

    @BeforeEach
    void setUp() {
        store = new InMemoryHistoryStore();
        record = new RecordHistoryEventUseCase(store, store, Clock.fixed(T4, ZoneOffset.UTC));
        listEvents = new ListHistoryEventsUseCase(store);
        getVehicleHistory = new GetVehicleHistoryUseCase(store);
        getUserHistory = new GetUserHistoryUseCase(store);
    }

    private UUID save(Instant ts, String source, HistoryEventType type, UUID corrId,
                      VehicleId vehicleId, List<VehicleId> indexed, UserId userId, ZoneRef zone) {
        UUID eventId = UUID.randomUUID();
        record.execute(new IncomingHistoryEvent(
                eventId, ts, source, type, "1.0.0", corrId, vehicleId, indexed, userId, zone, "{}"));
        
		return eventId;
    }

    @Test
    void listHistoryEventsOrdersReverseChronologicallyAndPaginates() {
        UUID flow = UUID.randomUUID();
        UUID e1 = save(T1, "urbanmove.acquisitions", HistoryEventType.VehiclePurchased, flow, VEH_1, List.of(VEH_1), null, TAFIRA);
        UUID e2 = save(T2, "urbanmove.reservations", HistoryEventType.VehicleReserved, flow, VEH_1, List.of(VEH_1), USER_1, TAFIRA);
        UUID e3 = save(T3, "urbanmove.rides", HistoryEventType.RideStarted, flow, VEH_1, List.of(VEH_1), USER_1, TAFIRA);
        UUID e4 = save(T4, "urbanmove.rides", HistoryEventType.RideFinished, flow, VEH_1, List.of(VEH_1), USER_1, TRIANA);

        List<UUID> collected = new ArrayList<>();
        String cursor = null;
        do {
            HistoryPage page = listEvents.execute(new HistoryQuery(null, null, null, null, null, null, null, 2, cursor));
            assertTrue(page.items().size() <= 2);
            page.items().forEach(item -> collected.add(item.eventId()));
            cursor = page.nextCursor();
        } while (cursor != null);

        assertEquals(List.of(e4, e3, e2, e1), collected);
    }

    @Test
    void listHistoryEventsSupportsAllFilterDimensionsAndReturnsEmptyPageWhenNoMatch() {
        UUID flowA = UUID.randomUUID();
        UUID flowB = UUID.randomUUID();
        UUID e1 = save(T1, "urbanmove.reservations", HistoryEventType.VehicleReserved, flowA, VEH_1, List.of(VEH_1), USER_1, TAFIRA);
        UUID e2 = save(T2, "urbanmove.rides", HistoryEventType.RideFinished, flowA, VEH_1, List.of(VEH_1), USER_1, TRIANA);
        save(T3, "urbanmove.reservations", HistoryEventType.VehicleReserved, flowB, VEH_2, List.of(VEH_2), USER_2, TRIANA);
        save(T4, "urbanmove.inventory", HistoryEventType.VehicleRetired, flowB, VEH_2, List.of(VEH_2), null, ZoneRef.NONE);

        assertEquals(List.of(e2, e1),
                listEvents.execute(new HistoryQuery(null, null, null, null, flowA, null, null, 50, null))
                        .items().stream().map(HistoryEvent::eventId).toList());

        assertEquals(List.of(e1),
                listEvents.execute(new HistoryQuery(USER_1, VEH_1, TAFIRA, HistoryEventType.VehicleReserved, null, T1, T1, 50, null))
                        .items().stream().map(HistoryEvent::eventId).toList());

        HistoryPage empty = listEvents.execute(new HistoryQuery(null, null, new ZoneId("vegueta"), null, null, null, null, 50, null));
        assertTrue(empty.items().isEmpty());
        assertNull(empty.nextCursor());
    }

    @Test
    void vehicleHistoryIncludesRelocationsAndDistinguishes404FromFilteredEmpty() {
        assertThrows(HistoryNotFoundException.class,
                () -> getVehicleHistory.execute(VEH_1, HistoryQuery.forTimeline(null, null, null, 50, null)));

        UUID e1 = save(T1, "urbanmove.acquisitions", HistoryEventType.VehiclePurchased, UUID.randomUUID(),
                VEH_1, List.of(VEH_1), null, TAFIRA);
        UUID e2 = save(T2, "urbanmove.relocation", HistoryEventType.RelocationOrderCompleted, UUID.randomUUID(),
                null, List.of(VEH_1, VEH_2), null, TRIANA);

        HistoryPage timeline = getVehicleHistory.execute(VEH_1, HistoryQuery.forTimeline(null, null, null, 50, null));
        assertEquals(List.of(e2, e1), timeline.items().stream().map(HistoryEvent::eventId).toList());
        assertNull(timeline.items().get(0).vehicleId());

        HistoryPage filteredOut = getVehicleHistory.execute(
                VEH_1, HistoryQuery.forTimeline(HistoryEventType.RideFinished, T3, T4, 50, null));
        assertTrue(filteredOut.items().isEmpty());
        assertNull(filteredOut.nextCursor());
    }

    @Test
    void userHistoryReturnsTimelineAndDistinguishes404FromFilteredEmpty() {
        assertThrows(HistoryNotFoundException.class,
                () -> getUserHistory.execute(USER_1, HistoryQuery.forTimeline(null, null, null, 50, null)));

        UUID e1 = save(T1, "urbanmove.reservations", HistoryEventType.VehicleReserved, UUID.randomUUID(),
                VEH_1, List.of(VEH_1), USER_1, TAFIRA);
        UUID e2 = save(T2, "urbanmove.rides", HistoryEventType.RideStarted, UUID.randomUUID(),
                VEH_1, List.of(VEH_1), USER_1, TAFIRA);
        save(T3, "urbanmove.reservations", HistoryEventType.VehicleReserved, UUID.randomUUID(),
                VEH_2, List.of(VEH_2), USER_2, TRIANA);

        HistoryPage timeline = getUserHistory.execute(USER_1, HistoryQuery.forTimeline(null, null, null, 50, null));
        assertEquals(List.of(e2, e1), timeline.items().stream().map(HistoryEvent::eventId).toList());

        HistoryPage filteredOut = getUserHistory.execute(
                USER_1, HistoryQuery.forTimeline(HistoryEventType.ReservationExpired, null, null, 50, null));
        assertTrue(filteredOut.items().isEmpty());
        assertNull(filteredOut.nextCursor());
    }
}
