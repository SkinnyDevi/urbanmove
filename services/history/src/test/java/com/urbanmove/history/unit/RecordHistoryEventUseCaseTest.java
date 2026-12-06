package com.urbanmove.history.unit;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.urbanmove.history.application.DuplicateEventException;
import com.urbanmove.history.application.EventOutcome;
import com.urbanmove.history.application.IncomingHistoryEvent;
import com.urbanmove.history.application.RecordHistoryEventUseCase;
import com.urbanmove.history.application.port.HistoryEventWriter;
import com.urbanmove.history.application.port.HistoryPage;
import com.urbanmove.history.application.port.HistoryQuery;
import com.urbanmove.history.domain.HistoryEvent;
import com.urbanmove.history.domain.HistoryEventType;
import com.urbanmove.history.domain.UserId;
import com.urbanmove.history.domain.VehicleId;
import com.urbanmove.history.domain.ZoneId;
import com.urbanmove.history.domain.ZoneRef;

/** Registro idempotente de eventos en history: proyección, duplicados y casos especiales. */
class RecordHistoryEventUseCaseTest {
    private static final Instant OCCURRED_AT = Instant.parse("2026-11-15T10:30:00.123Z");
    private static final Instant RECORDED_AT = Instant.parse("2026-11-15T10:30:01.456Z");
    private static final VehicleId VEH_1 = new VehicleId("veh-0001");
    private static final VehicleId VEH_2 = new VehicleId("veh-0002");
    private static final UserId USER_1 = new UserId("usr-0001");
    private static final ZoneId TAFIRA = new ZoneId("tafira");

    private InMemoryHistoryStore store;
    private RecordHistoryEventUseCase record;

    @BeforeEach
    void setUp() {
        store = new InMemoryHistoryStore();
        record = new RecordHistoryEventUseCase(store, store, Clock.fixed(RECORDED_AT, ZoneOffset.UTC));
    }

    @Test
    void recordsSingleVehicleEventAndStampsRecordedAtFromClock() {
        UUID eventId = UUID.randomUUID();
        UUID correlationId = UUID.randomUUID();
        IncomingHistoryEvent incoming = new IncomingHistoryEvent(
                eventId, OCCURRED_AT, "urbanmove.reservations", HistoryEventType.VehicleReserved, "1.0.0",
                correlationId, VEH_1, List.of(VEH_1), USER_1, TAFIRA, "{\"reservationId\":\"res-1\"}");

        assertEquals(EventOutcome.RECORDED, record.execute(incoming));
        assertTrue(store.isProcessed(eventId));

        HistoryPage page = store.search(new HistoryQuery(null, null, null, null, null, null, null, 50, null));
        assertEquals(1, page.items().size());
        HistoryEvent stored = page.items().get(0);
        assertEquals(eventId, stored.eventId());
        assertEquals(OCCURRED_AT, stored.timestamp());
        assertEquals(RECORDED_AT, stored.recordedAt());
        assertEquals(VEH_1, stored.vehicleId());
        assertEquals(USER_1, stored.userId());
        assertEquals(TAFIRA, stored.zoneRef());
    }

    @Test
    void duplicateEventIdDetectedBeforeWriteIsIgnored() {
        UUID eventId = UUID.randomUUID();
        IncomingHistoryEvent incoming = new IncomingHistoryEvent(
                eventId, OCCURRED_AT, "urbanmove.reservations", HistoryEventType.VehicleReserved, "1.0.0",
                UUID.randomUUID(), VEH_1, List.of(VEH_1), USER_1, TAFIRA, "{}");

        assertEquals(EventOutcome.RECORDED, record.execute(incoming));
        assertEquals(EventOutcome.DUPLICATE, record.execute(incoming));
        assertEquals(1, store.search(new HistoryQuery(null, null, null, null, null, null, null, 50, null)).items().size());
    }

    @Test
    void concurrentDuplicateDetectedByTransactionalWriterReturnsDuplicate() {
        UUID eventId = UUID.randomUUID();
        IncomingHistoryEvent incoming = new IncomingHistoryEvent(
                eventId, OCCURRED_AT, "urbanmove.rides", HistoryEventType.RideStarted, "1.0.0",
                UUID.randomUUID(), VEH_1, List.of(VEH_1), USER_1, TAFIRA, "{}");
        HistoryEventWriter racingWriter = event -> {
            throw new DuplicateEventException(event.eventId());
        };
        RecordHistoryEventUseCase racingUseCase = new RecordHistoryEventUseCase(
                racingWriter, id -> false, Clock.fixed(RECORDED_AT, ZoneOffset.UTC));

        assertEquals(EventOutcome.DUPLICATE, racingUseCase.execute(incoming));
    }

    @Test
    void multiVehicleRelocationCompletedIndexesAllVehiclesWhileKeepingVehicleIdNull() {
        UUID eventId = UUID.randomUUID();
        IncomingHistoryEvent relocation = new IncomingHistoryEvent(
                eventId, OCCURRED_AT, "urbanmove.relocation", HistoryEventType.RelocationOrderCompleted, "1.0.0",
                UUID.randomUUID(), null, List.of(VEH_1, VEH_2), null, TAFIRA, "{\"relocationOrderId\":\"rel-1\"}");

        assertEquals(EventOutcome.RECORDED, record.execute(relocation));

        HistoryPage global = store.search(new HistoryQuery(null, null, null, null, null, null, null, 50, null));
        assertEquals(1, global.items().size());
        assertNull(global.items().get(0).vehicleId());

        HistoryPage v1 = store.searchByVehicle(VEH_1, HistoryQuery.forTimeline(null, null, null, 50, null));
        HistoryPage v2 = store.searchByVehicle(VEH_2, HistoryQuery.forTimeline(null, null, null, 50, null));
        assertEquals(1, v1.items().size());
        assertEquals(1, v2.items().size());
        assertNull(v1.items().get(0).vehicleId());
        assertEquals(eventId, v1.items().get(0).eventId());
        assertEquals(eventId, v2.items().get(0).eventId());
    }

    @Test
    void vehicleRetiredUsesZoneRefNoneAndIsExcludedFromZoneFilters() {
        IncomingHistoryEvent retired = new IncomingHistoryEvent(
                UUID.randomUUID(), OCCURRED_AT, "urbanmove.inventory", HistoryEventType.VehicleRetired, "1.0.0",
                UUID.randomUUID(), VEH_1, List.of(VEH_1), null, ZoneRef.NONE, "{\"reason\":\"damaged\"}");

        assertEquals(EventOutcome.RECORDED, record.execute(retired));

        HistoryPage all = store.search(new HistoryQuery(null, null, null, null, null, null, null, 50, null));
        assertEquals(1, all.items().size());
        assertSame(ZoneRef.NONE, all.items().get(0).zoneRef());
        assertNull(all.items().get(0).zoneRef().asNullableValue());

        HistoryPage byZone = store.search(new HistoryQuery(null, null, TAFIRA, null, null, null, null, 50, null));
        assertTrue(byZone.items().isEmpty());
    }

    @Test
    void relocationOrderCreatedStoresNullVehicleIdAndEmptyIndexedVehicleList() {
        IncomingHistoryEvent created = new IncomingHistoryEvent(
                UUID.randomUUID(), OCCURRED_AT, "urbanmove.relocation", HistoryEventType.RelocationOrderCreated, "1.0.0",
                UUID.randomUUID(), null, List.of(), null, TAFIRA, "{\"relocationOrderId\":\"rel-9\"}");

        assertEquals(EventOutcome.RECORDED, record.execute(created));

        HistoryPage all = store.search(new HistoryQuery(null, null, null, null, null, null, null, 50, null));
        assertEquals(1, all.items().size());
        assertNull(all.items().get(0).vehicleId());
        assertTrue(all.items().get(0).indexedVehicleIds().isEmpty());
        assertNull(all.items().get(0).userId());
        assertEquals(TAFIRA, all.items().get(0).zoneRef());
    }
}
