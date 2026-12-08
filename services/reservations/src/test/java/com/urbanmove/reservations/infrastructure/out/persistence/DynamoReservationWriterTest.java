package com.urbanmove.reservations.infrastructure.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.architecture.model.reservation.DomainEvent;
import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import com.urbanmove.reservations.infrastructure.out.events.EventEnvelopes;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Tests unitarios de `DynamoReservationWriter`: prioridades de índices, reintentos y respaldo de RideFinished. */
final class DynamoReservationWriterTest {

    private static final Instant T0 = Instant.parse("2026-11-15T09:00:00.000Z");
    private static final Instant EXP = Instant.parse("2026-11-15T09:15:00.000Z");
    private static final Clock CLOCK = Clock.fixed(T0, ZoneOffset.UTC);
    private static final EventEnvelopes ENVELOPES = new EventEnvelopes(new ObjectMapper());

    @Test
    void createPrioritizesIdempotencyOverVehicleRideOverVehicleHoldOverUserHold() {
        Reservation.Active active = sampleActive();
        IdempotencyStore.IdempotencyRecord record =
                new IdempotencyStore.IdempotencyRecord("CREATE_RESERVATION", "usr-1:veh-1", active.reservationId());
        List<EventDispatcher.OutgoingEvent> events = List.of(new EventDispatcher.OutgoingEvent(
                UUID.randomUUID(),
                active.originCorrelationId(),
                new DomainEvent.VehicleReserved(
                        active.reservationId(),
                        active.vehicleId(),
                        active.vehicleType(),
                        active.userId(),
                        active.zoneId(),
                        active.expiresAt(),
                        T0)));

        // Fallan 1 y 4 a la vez -> debe ganar 4 (IdempotencyKeyConflict)
        DynamoReservationWriter writer = writerReturning(txCanceled("None", "ConditionalCheckFailed", "None", "None", "ConditionalCheckFailed", "None"));
        assertInstanceOf(
                ReservationWriter.CreateOutcome.IdempotencyKeyConflict.class,
                writer.create(active, UUID.randomUUID(), record, events, T0));

        // Fallan 3 y 1 -> gana 3 (VehicleInUseConflict)
        writer = writerReturning(txCanceled("None", "ConditionalCheckFailed", "None", "ConditionalCheckFailed", "None", "None"));
        assertInstanceOf(
                ReservationWriter.CreateOutcome.VehicleInUseConflict.class,
                writer.create(active, UUID.randomUUID(), record, events, T0));

        // Fallan 1 y 2 -> gana 1 (VehicleHoldConflict)
        writer = writerReturning(txCanceled("None", "ConditionalCheckFailed", "ConditionalCheckFailed", "None", "None", "None"));
        assertInstanceOf(
                ReservationWriter.CreateOutcome.VehicleHoldConflict.class,
                writer.create(active, UUID.randomUUID(), record, events, T0));

        // Falla 2 -> UserHoldConflict
        writer = writerReturning(txCanceled("None", "None", "ConditionalCheckFailed", "None", "None", "None"));
        assertInstanceOf(
                ReservationWriter.CreateOutcome.UserHoldConflict.class,
                writer.create(active, UUID.randomUUID(), record, events, T0));
    }

    @Test
    void expireDistinguishesAlreadyClosedFromBrokenHoldInvariant() {
        Reservation.Expired expired = new Reservation.Expired(
                new ReservationId("res-1"),
                new VehicleId("veh-1"),
                VehicleType.SCOOTER,
                new UserId("usr-1"),
                new ZoneId("tafira"),
                T0,
                EXP,
                UUID.randomUUID(),
                2L,
                EXP);
        List<EventDispatcher.OutgoingEvent> events = List.of(new EventDispatcher.OutgoingEvent(
                UUID.randomUUID(),
                expired.originCorrelationId(),
                new DomainEvent.ReservationExpired(
                        expired.reservationId(),
                        expired.vehicleId(),
                        expired.vehicleType(),
                        expired.userId(),
                        expired.zoneId(),
                        T0,
                        EXP,
                        EXP)));

        // Índice 0 -> AlreadyClosedOrModified
        assertInstanceOf(
                ReservationWriter.ExpireOutcome.AlreadyClosedOrModified.class,
                writerReturning(txCanceled("ConditionalCheckFailed", "None", "None", "None"))
                        .expire(expired, 1L, events));

        // Índice 0 OK, índice 1 falla -> BrokenHoldInvariant
        assertInstanceOf(
                ReservationWriter.ExpireOutcome.BrokenHoldInvariant.class,
                writerReturning(txCanceled("None", "ConditionalCheckFailed", "None", "None"))
                        .expire(expired, 1L, events));
    }

    @Test
    void retriesTransactionConflictThreeTimesAndTranslatesOrRethrows() {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger sleeps = new AtomicInteger();
        DynamoDbClient stub = stubDynamo(req -> {
            calls.incrementAndGet();
            throw txCanceled("TransactionConflict", "None", "None", "None", "None", "None");
        });
        DynamoReservationWriter writer =
                new DynamoReservationWriter(stub, "urbanmove-reservations", ENVELOPES, CLOCK, 3, ms -> sleeps.incrementAndGet());

        // En TX-CREATE tras 3 reintentos (4 intentos totales) devuelve ConcurrentConflict
        Reservation.Active active = sampleActive();
        var outcome = writer.create(
                active,
                UUID.randomUUID(),
                new IdempotencyStore.IdempotencyRecord("CREATE_RESERVATION", "usr-1:veh-1", active.reservationId()),
                List.of(),
                T0);
        assertInstanceOf(ReservationWriter.CreateOutcome.ConcurrentConflict.class, outcome);
        assertEquals(4, calls.get());
        assertEquals(3, sleeps.get());

        // En TX-RIDE-STARTED tras agotar reintentos relanza TransactionCanceledException (sin ACK en SQS)
        calls.set(0);
        ReservationWriter.RideStartedPlan plan = new ReservationWriter.RideStartedPlan(
                UUID.randomUUID(), T0, Optional.empty(), Optional.empty(), List.of());
        assertThrows(TransactionCanceledException.class, () -> writer.applyRideStarted(plan));
        assertEquals(4, calls.get());
    }

    @Test
    void rideFinishedFallsBackToTombstoneWhenVehicleRideBelongsToAnotherRide() {
        Queue<Object> responses = new ArrayDeque<>();
        responses.add(txCanceled("None", "None", "ConditionalCheckFailed"));
        responses.add(TransactWriteItemsResponse.builder().build());

        AtomicInteger capturedSecondTxSize = new AtomicInteger();
        DynamoDbClient stub = stubDynamo(req -> {
            Object next = responses.remove();
            if (next instanceof RuntimeException e) {
                throw e;
            }
            capturedSecondTxSize.set(req.transactItems().size());
            return (TransactWriteItemsResponse) next;
        });

        DynamoReservationWriter writer =
                new DynamoReservationWriter(stub, "urbanmove-reservations", ENVELOPES, CLOCK, 3, ms -> {});
        var result = assertInstanceOf(
                ReservationWriter.RideFinishedWriteOutcome.Applied.class,
                writer.applyRideFinished(
                        UUID.randomUUID(), new RideId("ride-1"), new VehicleId("veh-1"), T0, T0));

        assertEquals(false, result.activeRideMarkerRemoved());
        assertEquals(2, capturedSecondTxSize.get());
    }

    private static Reservation.Active sampleActive() {
        return new Reservation.Active(
                new ReservationId("res-1"),
                new VehicleId("veh-1"),
                VehicleType.SCOOTER,
                new UserId("usr-1"),
                new ZoneId("tafira"),
                T0,
                EXP,
                UUID.randomUUID(),
                1L);
    }

    private static DynamoReservationWriter writerReturning(TransactionCanceledException failure) {
        DynamoDbClient stub = stubDynamo(req -> {
            throw failure;
        });
        return new DynamoReservationWriter(stub, "urbanmove-reservations", ENVELOPES, CLOCK, 0, ms -> {});
    }

    private static DynamoDbClient stubDynamo(
            Function<TransactWriteItemsRequest, TransactWriteItemsResponse> handler) {
        return (DynamoDbClient) Proxy.newProxyInstance(
                DynamoDbClient.class.getClassLoader(),
                new Class<?>[] {DynamoDbClient.class},
                (proxy, method, args) -> {
                    if ("transactWriteItems".equals(method.getName())) {
                        TransactWriteItemsRequest req;
                        if (args[0] instanceof TransactWriteItemsRequest direct) {
                            req = direct;
                        } else {
                            @SuppressWarnings("unchecked")
                            var consumer = (java.util.function.Consumer<TransactWriteItemsRequest.Builder>) args[0];
                            TransactWriteItemsRequest.Builder builder = TransactWriteItemsRequest.builder();
                            consumer.accept(builder);
                            req = builder.build();
                        }
                        return handler.apply(req);
                    }
                    throw new UnsupportedOperationException("Unexpected DynamoDB method: " + method.getName());
                });
    }

    private static TransactionCanceledException txCanceled(String... codes) {
        List<CancellationReason> reasons = java.util.Arrays.stream(codes)
                .map(code -> CancellationReason.builder().code(code).build())
                .toList();
        return TransactionCanceledException.builder()
                .message("Transaction cancelled")
                .cancellationReasons(reasons)
                .build();
    }
}
