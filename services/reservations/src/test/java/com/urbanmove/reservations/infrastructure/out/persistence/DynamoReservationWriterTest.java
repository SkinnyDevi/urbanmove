package com.urbanmove.reservations.infrastructure.out.persistence;

import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.EXP;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.T0;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.describe;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.outgoing;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.reservationWriter;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.sampleActive;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.stubDynamo;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.stubFailing;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.txCanceled;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.DomainEvent;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationDetails;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationWindow;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.IdempotentParameterMismatchException;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionInProgressException;

/** Tests unitarios de `DynamoReservationWriter`: orden de los ítems, prioridades de índices y reintentos. */
final class DynamoReservationWriterTest {

    @Test
    void createPrioritizesIdempotencyOverVehicleRideOverVehicleHoldOverUserHold() {
        ActiveReservation active = sampleActive();
        IdempotencyStore.IdempotencyRecord record =
                new IdempotencyStore.IdempotencyRecord("CREATE_RESERVATION", "usr-1:veh-1", active.reservationId());
        List<EventDispatcher.OutgoingEvent> events = List.of(new EventDispatcher.OutgoingEvent(
                UUID.randomUUID(),
                active.originCorrelationId(),
                new DomainEvent.VehicleReserved(active.details(), T0)));

        // Fallan 1 y 4 a la vez -> debe ganar 4 (IdempotencyKeyConflict)
        ReservationWriter writer = reservationWriter(stubFailing(txCanceled("None", "ConditionalCheckFailed", "None", "None", "ConditionalCheckFailed", "None")));
        assertInstanceOf(
                ReservationWriter.CreateOutcome.IdempotencyKeyConflict.class,
                writer.create(active, UUID.randomUUID(), record, events, T0));

        // Fallan 3 y 1 -> gana 3 (VehicleInUseConflict)
        writer = reservationWriter(stubFailing(txCanceled("None", "ConditionalCheckFailed", "None", "ConditionalCheckFailed", "None", "None")));
        assertInstanceOf(
                ReservationWriter.CreateOutcome.VehicleInUseConflict.class,
                writer.create(active, UUID.randomUUID(), record, events, T0));

        // Fallan 1 y 2 -> gana 1 (VehicleHoldConflict)
        writer = reservationWriter(stubFailing(txCanceled("None", "ConditionalCheckFailed", "ConditionalCheckFailed", "None", "None", "None")));
        assertInstanceOf(
                ReservationWriter.CreateOutcome.VehicleHoldConflict.class,
                writer.create(active, UUID.randomUUID(), record, events, T0));

        // Falla 2 -> UserHoldConflict
        writer = reservationWriter(stubFailing(txCanceled("None", "None", "ConditionalCheckFailed", "None", "None", "None")));
        assertInstanceOf(
                ReservationWriter.CreateOutcome.UserHoldConflict.class,
                writer.create(active, UUID.randomUUID(), record, events, T0));
    }

    @Test
    void retriesTransactionConflictThreeTimesAndTranslatesIt() {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger sleeps = new AtomicInteger();
        DynamoDbClient stub = stubDynamo(req -> {
            calls.incrementAndGet();
            throw txCanceled("TransactionConflict", "None", "None", "None", "None", "None");
        });
        ReservationWriter writer = reservationWriter(stub, 3, ms -> sleeps.incrementAndGet());

        // En TX-CREATE tras 3 reintentos (4 intentos totales) devuelve ConcurrentConflict
        ActiveReservation active = sampleActive();
        var outcome = writer.create(
                active,
                UUID.randomUUID(),
                new IdempotencyStore.IdempotencyRecord("CREATE_RESERVATION", "usr-1:veh-1", active.reservationId()),
                List.of(),
                T0);
        assertInstanceOf(ReservationWriter.CreateOutcome.ConcurrentConflict.class, outcome);
        assertEquals(4, calls.get());
        assertEquals(3, sleeps.get());
    }

    @Test
    void reusesClientRequestTokenOnTransactionInProgressGeneratesNewOnCanceledAndPropagatesMismatch() {
        ActiveReservation active = sampleActive();
        IdempotencyStore.IdempotencyRecord record =
                new IdempotencyStore.IdempotencyRecord("CREATE_RESERVATION", "usr-1:veh-1", active.reservationId());

        // 1. TransactionInProgressException en llamada 1 y éxito en llamada 2 -> mismo token y Created (201 + Location)
        List<String> inProgressTokens = new ArrayList<>();
        List<TransactWriteItemsRequest> inProgressRequests = new ArrayList<>();
        DynamoDbClient recoverInProgressStub = stubDynamo(req -> {
            assertNotNull(req.clientRequestToken());
            assertFalse(req.clientRequestToken().isBlank());
            assertTrue(req.clientRequestToken().length() <= 36);
            inProgressTokens.add(req.clientRequestToken());
            inProgressRequests.add(req);
            if (inProgressTokens.size() == 1) {
                throw TransactionInProgressException.builder().message("in progress").build();
            }
            return TransactWriteItemsResponse.builder().build();
        });
        ReservationWriter recoverWriter = reservationWriter(recoverInProgressStub, 2, ms -> {});
        assertInstanceOf(
                ReservationWriter.CreateOutcome.Created.class,
                recoverWriter.create(active, UUID.randomUUID(), record, List.of(), T0));
        assertEquals(2, inProgressTokens.size());
        assertEquals(inProgressTokens.get(0), inProgressTokens.get(1), "TransactionInProgress retry must reuse the same clientRequestToken");
        assertEquals(inProgressRequests.get(0), inProgressRequests.get(1), "TransactionInProgress retry must reuse the exact same request");

        // 2. TransactionInProgressException agotado -> todos los reintentos conservan el mismo token
        List<String> exhaustedInProgressTokens = new ArrayList<>();
        DynamoDbClient exhaustedInProgressStub = stubDynamo(req -> {
            exhaustedInProgressTokens.add(req.clientRequestToken());
            throw TransactionInProgressException.builder().message("still in progress").build();
        });
        ReservationWriter exhaustedInProgressWriter = reservationWriter(exhaustedInProgressStub, 2, ms -> {});
        assertInstanceOf(
                ReservationWriter.CreateOutcome.ConcurrentConflict.class,
                exhaustedInProgressWriter.create(active, UUID.randomUUID(), record, List.of(), T0));
        assertEquals(3, exhaustedInProgressTokens.size());
        assertEquals(1, new HashSet<>(exhaustedInProgressTokens).size());

        // 3. TransactionCanceledException(TransactionConflict) -> token nuevo en cada reintento lógico
        List<String> conflictTokens = new ArrayList<>();
        DynamoDbClient conflictStub = stubDynamo(req -> {
            conflictTokens.add(req.clientRequestToken());
            throw txCanceled("TransactionConflict", "None", "None", "None", "None", "None");
        });
        ReservationWriter conflictWriter = reservationWriter(conflictStub, 2, ms -> {});
        assertInstanceOf(
                ReservationWriter.CreateOutcome.ConcurrentConflict.class,
                conflictWriter.create(active, UUID.randomUUID(), record, List.of(), T0));
        assertEquals(3, conflictTokens.size());
        assertEquals(3, new HashSet<>(conflictTokens).size(), "TransactionCanceled retry must generate a fresh clientRequestToken");

        // 4. IdempotentParameterMismatchException no se reintenta y se propaga como error
        AtomicInteger mismatchCalls = new AtomicInteger();
        DynamoDbClient mismatchStub = stubDynamo(req -> {
            mismatchCalls.incrementAndGet();
            throw IdempotentParameterMismatchException.builder().message("mismatch").build();
        });
        ReservationWriter mismatchWriter = reservationWriter(mismatchStub, 3, ms -> {});
        assertThrows(
                IdempotentParameterMismatchException.class,
                () -> mismatchWriter.create(active, UUID.randomUUID(), record, List.of(), T0));
        assertEquals(1, mismatchCalls.get());
    }

    @Test
    void translatesConditionalCheckFailedBeforeTransactionConflictWhenReasonsAreMixedN1() {
        ActiveReservation active = sampleActive();
        IdempotencyStore.IdempotencyRecord createRecord =
                new IdempotencyStore.IdempotencyRecord("CREATE_RESERVATION", "usr-1:veh-1", active.reservationId());
        IdempotencyStore.IdempotencyRecord cancelRecord =
                new IdempotencyStore.IdempotencyRecord("CANCEL_RESERVATION", "usr-1:res-1:", active.reservationId());
        CancelledReservation cancelled = new CancelledReservation(
                new ReservationDetails(
                        active.reservationId(), active.vehicleId(), active.vehicleType(), active.userId(), active.zoneId(),
                        new ReservationWindow(T0, EXP), active.originCorrelationId()),
                2L, T0.plusSeconds(10), Optional.empty());

        // TX-CREATE: mezcla TransactionConflict en índice 1 + ConditionalCheckFailed en índice 4 -> IdempotencyKeyConflict (1 llamada, 0 esperas)
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger sleeps = new AtomicInteger();
        ReservationWriter retryingMixedCreate1 =
                reservationWriter(stubFailing(txCanceled("None", "TransactionConflict", "None", "None", "ConditionalCheckFailed", "None"), calls), 3, ms -> sleeps.incrementAndGet());
        assertInstanceOf(
                ReservationWriter.CreateOutcome.IdempotencyKeyConflict.class,
                retryingMixedCreate1.create(active, UUID.randomUUID(), createRecord, List.of(), T0));
        assertEquals(1, calls.get());
        assertEquals(0, sleeps.get());

        // TX-CREATE: mezcla ConditionalCheckFailed en índice 1 + TransactionConflict en índice 2 -> VehicleHoldConflict (1 llamada, 0 esperas)
        calls.set(0);
        sleeps.set(0);
        ReservationWriter retryingMixedCreate2 =
                reservationWriter(stubFailing(txCanceled("None", "ConditionalCheckFailed", "TransactionConflict", "None", "None", "None"), calls), 3, ms -> sleeps.incrementAndGet());
        assertInstanceOf(
                ReservationWriter.CreateOutcome.VehicleHoldConflict.class,
                retryingMixedCreate2.create(active, UUID.randomUUID(), createRecord, List.of(), T0));
        assertEquals(1, calls.get());
        assertEquals(0, sleeps.get());

        // TX-CANCEL: mezcla TransactionConflict en índice 0 + ConditionalCheckFailed en índice 3 -> IdempotencyKeyConflict (1 llamada, 0 esperas)
        calls.set(0);
        sleeps.set(0);
        ReservationWriter retryingMixedCancel1 =
                reservationWriter(stubFailing(txCanceled("TransactionConflict", "None", "None", "ConditionalCheckFailed", "None"), calls), 3, ms -> sleeps.incrementAndGet());
        assertInstanceOf(
                ReservationWriter.CancelOutcome.IdempotencyKeyConflict.class,
                retryingMixedCancel1.cancel(cancelled, 1L, T0.plusSeconds(10), UUID.randomUUID(), cancelRecord, List.of()));
        assertEquals(1, calls.get());
        assertEquals(0, sleeps.get());

        // TX-CANCEL: mezcla ConditionalCheckFailed en índice 0 + TransactionConflict en índice 3 -> StateOrVersionConflict (1 llamada, 0 esperas)
        calls.set(0);
        sleeps.set(0);
        ReservationWriter retryingMixedCancel2 =
                reservationWriter(stubFailing(txCanceled("ConditionalCheckFailed", "None", "None", "TransactionConflict", "None"), calls), 3, ms -> sleeps.incrementAndGet());
        assertInstanceOf(
                ReservationWriter.CancelOutcome.StateOrVersionConflict.class,
                retryingMixedCancel2.cancel(cancelled, 1L, T0.plusSeconds(10), UUID.randomUUID(), cancelRecord, List.of()));
        assertEquals(1, calls.get());
        assertEquals(0, sleeps.get());
    }

    @Test
    void createAndCancelSendTheirItemsInTheOrderTheFailuresAreReadIn() {
        AtomicReference<TransactWriteItemsRequest> sent = new AtomicReference<>();
        ReservationWriter writer = reservationWriter(stubDynamo(req -> {
            sent.set(req);
            return TransactWriteItemsResponse.builder().build();
        }));
        ActiveReservation active = sampleActive();
        UUID key = UUID.fromString("33333333-3333-4333-8333-333333333333");
        IdempotencyStore.IdempotencyRecord record =
                new IdempotencyStore.IdempotencyRecord("CREATE_RESERVATION", "usr-1:veh-1", active.reservationId());

        writer.create(
                active, key, record, List.of(outgoing("11111111-1111-4111-8111-111111111111", new DomainEvent.VehicleReserved(active.details(), T0))), T0);
        assertEquals(
                List.of(
                        "PUT RESERVATION#res-1 IF attribute_not_exists(pk) {}",
                        "PUT VEHICLE#veh-1#HOLD IF attribute_not_exists(pk) {}",
                        "PUT USER#usr-1#HOLD IF attribute_not_exists(pk) {}",
                        "CHECK VEHICLE#veh-1#RIDE IF attribute_not_exists(pk) OR expiresAt < :nowEpoch {:nowEpoch=1794733200}",
                        "PUT IDEMPOTENCY#33333333-3333-4333-8333-333333333333 IF attribute_not_exists(pk) {}",
                        "PUT OUTBOX#11111111-1111-4111-8111-111111111111 IF attribute_not_exists(pk) {}"),
                describe(sent.get()));
        Map<String, AttributeValue> idempotencyItem = sent.get().transactItems().get(4).put().item();
        assertEquals("1794819600", idempotencyItem.get("expiresAt").n());
        assertFalse(idempotencyItem.containsKey("entityType"));
        assertFalse(sent.get().transactItems().get(5).put().item().containsKey("entityType"));

        CancelledReservation cancelled =
                new CancelledReservation(active.details(), 2L, T0.plusSeconds(10), Optional.empty());
        writer.cancel(
                cancelled,
                1L,
                T0.plusSeconds(10),
                key,
                record,
                List.of(outgoing("11111111-1111-4111-8111-111111111111", new DomainEvent.VehicleReserved(active.details(), T0))));
        assertEquals(
                List.of(
                        "PUT RESERVATION#res-1 IF attribute_exists(pk) AND #status = :active AND version = :expected"
                                + " AND holdExpiresAt > :now {:active=ACTIVE, :expected=1, :now=2026-11-15T09:00:10.000Z}",
                        "DELETE VEHICLE#veh-1#HOLD IF attribute_not_exists(pk) OR reservationId = :resId {:resId=res-1}",
                        "DELETE USER#usr-1#HOLD IF attribute_not_exists(pk) OR reservationId = :resId {:resId=res-1}",
                        "PUT IDEMPOTENCY#33333333-3333-4333-8333-333333333333 IF attribute_not_exists(pk) {}",
                        "PUT OUTBOX#11111111-1111-4111-8111-111111111111 IF attribute_not_exists(pk) {}"),
                describe(sent.get()));
    }
}
