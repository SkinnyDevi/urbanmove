package com.urbanmove.reservations.infrastructure.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import com.urbanmove.reservations.architecture.usecases.expiration.ExpireReservationsUseCase;
import com.urbanmove.reservations.infrastructure.aws.AwsClients;
import com.urbanmove.reservations.infrastructure.out.events.EventEnvelopes;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.IdempotentParameterMismatchException;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.TransactionInProgressException;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemResponse;

/** Tests unitarios de `DynamoReservationWriter`: prioridades de índices, reintentos y respaldo de RideFinished. */
final class DynamoReservationWriterTest {

    private static final Instant T0 = Instant.parse("2026-11-15T09:00:00.000Z");
    private static final Instant EXP = Instant.parse("2026-11-15T09:15:00.000Z");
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
                new DynamoReservationWriter(stub, "urbanmove-reservations", ENVELOPES, 3, ms -> sleeps.incrementAndGet());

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
                new DynamoReservationWriter(stub, "urbanmove-reservations", ENVELOPES, 3, ms -> {});
        assertInstanceOf(
                ReservationWriter.RideFinishedWriteOutcome.MarkerOwnedByOtherRide.class,
                writer.applyRideFinished(
                        UUID.randomUUID(), new RideId("ride-1"), new VehicleId("veh-1"), T0, T0));

        assertEquals(2, capturedSecondTxSize.get());

        // Transacción completa sin conflicto -> MarkerReleasedOrAbsent
        DynamoReservationWriter okWriter = new DynamoReservationWriter(
                stubDynamo(req -> TransactWriteItemsResponse.builder().build()),
                "urbanmove-reservations",
                ENVELOPES,
                3,
                ms -> {});
        assertInstanceOf(
                ReservationWriter.RideFinishedWriteOutcome.MarkerReleasedOrAbsent.class,
                okWriter.applyRideFinished(
                        UUID.randomUUID(), new RideId("ride-2"), new VehicleId("veh-2"), T0, T0));
    }

    @Test
    void reusesClientRequestTokenOnTransactionInProgressGeneratesNewOnCanceledAndPropagatesMismatch() {
        Reservation.Active active = sampleActive();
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
        DynamoReservationWriter recoverWriter =
                new DynamoReservationWriter(recoverInProgressStub, "urbanmove-reservations", ENVELOPES, 2, ms -> {});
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
        DynamoReservationWriter exhaustedInProgressWriter =
                new DynamoReservationWriter(exhaustedInProgressStub, "urbanmove-reservations", ENVELOPES, 2, ms -> {});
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
        DynamoReservationWriter conflictWriter =
                new DynamoReservationWriter(conflictStub, "urbanmove-reservations", ENVELOPES, 2, ms -> {});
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
        DynamoReservationWriter mismatchWriter =
                new DynamoReservationWriter(mismatchStub, "urbanmove-reservations", ENVELOPES, 3, ms -> {});
        assertThrows(
                IdempotentParameterMismatchException.class,
                () -> mismatchWriter.create(active, UUID.randomUUID(), record, List.of(), T0));
        assertEquals(1, mismatchCalls.get());
    }

    @Test
    void sweepExpirationUsesZeroRetriesShortTimeoutsQuarantineAndWorstCaseBoundBelowLambdaTimeout() {
        AtomicInteger txCalls = new AtomicInteger();
        AtomicInteger sleeps = new AtomicInteger();
        AtomicReference<Duration> txCallTimeout = new AtomicReference<>();
        AtomicReference<UpdateItemRequest> quarantineRequest = new AtomicReference<>();
        AtomicReference<QueryRequest> queryRequest = new AtomicReference<>();

        DynamoDbClient stub = (DynamoDbClient) Proxy.newProxyInstance(
                DynamoDbClient.class.getClassLoader(),
                new Class<?>[] {DynamoDbClient.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "transactWriteItems" -> {
                        TransactWriteItemsRequest req = (TransactWriteItemsRequest) args[0];
                        txCalls.incrementAndGet();
                        txCallTimeout.set(req.overrideConfiguration().flatMap(c -> c.apiCallTimeout()).orElse(null));
                        throw txCanceled("TransactionConflict", "None", "None", "None");
                    }
                    case "updateItem" -> {
                        quarantineRequest.set((UpdateItemRequest) args[0]);
                        yield UpdateItemResponse.builder().build();
                    }
                    case "query" -> {
                        queryRequest.set((QueryRequest) args[0]);
                        yield QueryResponse.builder().items(List.of()).build();
                    }
                    default -> throw new UnsupportedOperationException("Unexpected method: " + method.getName());
                });

        DynamoReservationWriter writer =
                new DynamoReservationWriter(stub, "urbanmove-reservations", ENVELOPES, 3, ms -> sleeps.incrementAndGet());
        Reservation.Active active = sampleActive();
        Reservation.Expired expired = new Reservation.Expired(
                active.reservationId(),
                active.vehicleId(),
                active.vehicleType(),
                active.userId(),
                active.zoneId(),
                active.reservedAt(),
                active.expiresAt(),
                active.originCorrelationId(),
                2L,
                active.expiresAt());

        // 1. expireForSweep NO reintenta conflictos y aplica SWEEP_TX_TIMEOUT (500 ms)
        assertInstanceOf(
                ReservationWriter.ExpireOutcome.ConcurrentConflict.class,
                writer.expireForSweep(expired, 1L, List.of()));
        assertEquals(1, txCalls.get(), "Sweep TX-EXP must not retry conflicts");
        assertEquals(0, sleeps.get(), "Sweep TX-EXP must not sleep on conflict");
        assertEquals(AwsClients.SWEEP_TX_TIMEOUT, txCallTimeout.get());

        // 2. quarantineBrokenHold mueve gsi1pk a BROKEN_HOLDS con SWEEP_QUARANTINE_TIMEOUT (300 ms)
        writer.quarantineBrokenHold(active);
        UpdateItemRequest qReq = quarantineRequest.get();
        assertNotNull(qReq);
        assertEquals(ReservationsTable.BROKEN_HOLDS_PARTITION, qReq.expressionAttributeValues().get(":broken").s());
        assertEquals(
                Optional.of(AwsClients.SWEEP_QUARANTINE_TIMEOUT),
                qReq.overrideConfiguration().flatMap(c -> c.apiCallTimeout()));

        // 3. findExpiredActiveCandidates aplica SWEEP_QUERY_TIMEOUT (400 ms)
        DynamoReservationReader reader = new DynamoReservationReader(stub, "urbanmove-reservations");
        reader.findExpiredActiveCandidates(EXP, 50, Optional.empty());
        assertEquals(
                Optional.of(AwsClients.SWEEP_QUERY_TIMEOUT),
                queryRequest.get().overrideConfiguration().flatMap(c -> c.apiCallTimeout()));

        // 4. Demostración matemática de cota superior del servidor < HTTP_TIMEOUT de Lambda (3000 ms)
        Duration worstCaseAfterTx = AwsClients.SWEEP_QUARANTINE_TIMEOUT.compareTo(AwsClients.SWEEP_DISPATCH_TIMEOUT) >= 0
                ? AwsClients.SWEEP_QUARANTINE_TIMEOUT
                : AwsClients.SWEEP_DISPATCH_TIMEOUT;
        Duration worstCasePerCandidate = AwsClients.SWEEP_TX_TIMEOUT.plus(worstCaseAfterTx);
        assertEquals(ExpireReservationsUseCase.DEFAULT_WORST_CASE_PER_PAGE, AwsClients.SWEEP_QUERY_TIMEOUT);
        assertEquals(ExpireReservationsUseCase.DEFAULT_WORST_CASE_PER_CANDIDATE, worstCasePerCandidate);
        Duration lambdaDefaultHttpTimeout = Duration.ofMillis(3_000);
        // Antes de cada página/candidato se exige now < deadline - worstCase, por lo que el peor caso total <= deadline
        assertTrue(
                ExpireReservationsUseCase.DEFAULT_TIME_BUDGET.compareTo(lambdaDefaultHttpTimeout) < 0,
                "Server sweep worst case " + ExpireReservationsUseCase.DEFAULT_TIME_BUDGET
                        + " must be strictly below Lambda HTTP_TIMEOUT " + lambdaDefaultHttpTimeout);
    }

    @Test
    void translatesConditionalCheckFailedBeforeTransactionConflictWhenReasonsAreMixedN1() {
        Reservation.Active active = sampleActive();
        IdempotencyStore.IdempotencyRecord createRecord =
                new IdempotencyStore.IdempotencyRecord("CREATE_RESERVATION", "usr-1:veh-1", active.reservationId());
        IdempotencyStore.IdempotencyRecord cancelRecord =
                new IdempotencyStore.IdempotencyRecord("CANCEL_RESERVATION", "usr-1:res-1:", active.reservationId());
        Reservation.Cancelled cancelled = new Reservation.Cancelled(
                active.reservationId(),
                active.vehicleId(),
                active.vehicleType(),
                active.userId(),
                active.zoneId(),
                T0,
                EXP,
                active.originCorrelationId(),
                2L,
                T0.plusSeconds(10),
                Optional.empty());
        Reservation.Expired expired = new Reservation.Expired(
                active.reservationId(),
                active.vehicleId(),
                active.vehicleType(),
                active.userId(),
                active.zoneId(),
                T0,
                EXP,
                active.originCorrelationId(),
                2L,
                EXP);

        // TX-CREATE: mezcla TransactionConflict en índice 1 + ConditionalCheckFailed en índice 4 -> IdempotencyKeyConflict (1 llamada, 0 esperas)
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger sleeps = new AtomicInteger();
        DynamoReservationWriter retryingMixedCreate1 =
                writerReturningWithRetries(txCanceled("None", "TransactionConflict", "None", "None", "ConditionalCheckFailed", "None"), 3, calls, sleeps);
        assertInstanceOf(
                ReservationWriter.CreateOutcome.IdempotencyKeyConflict.class,
                retryingMixedCreate1.create(active, UUID.randomUUID(), createRecord, List.of(), T0));
        assertEquals(1, calls.get());
        assertEquals(0, sleeps.get());

        // TX-CREATE: mezcla ConditionalCheckFailed en índice 1 + TransactionConflict en índice 2 -> VehicleHoldConflict (1 llamada, 0 esperas)
        calls.set(0);
        sleeps.set(0);
        DynamoReservationWriter retryingMixedCreate2 =
                writerReturningWithRetries(txCanceled("None", "ConditionalCheckFailed", "TransactionConflict", "None", "None", "None"), 3, calls, sleeps);
        assertInstanceOf(
                ReservationWriter.CreateOutcome.VehicleHoldConflict.class,
                retryingMixedCreate2.create(active, UUID.randomUUID(), createRecord, List.of(), T0));
        assertEquals(1, calls.get());
        assertEquals(0, sleeps.get());

        // TX-CANCEL: mezcla TransactionConflict en índice 0 + ConditionalCheckFailed en índice 3 -> IdempotencyKeyConflict (1 llamada, 0 esperas)
        calls.set(0);
        sleeps.set(0);
        DynamoReservationWriter retryingMixedCancel1 =
                writerReturningWithRetries(txCanceled("TransactionConflict", "None", "None", "ConditionalCheckFailed", "None"), 3, calls, sleeps);
        assertInstanceOf(
                ReservationWriter.CancelOutcome.IdempotencyKeyConflict.class,
                retryingMixedCancel1.cancel(cancelled, 1L, T0.plusSeconds(10), UUID.randomUUID(), cancelRecord, List.of()));
        assertEquals(1, calls.get());
        assertEquals(0, sleeps.get());

        // TX-CANCEL: mezcla ConditionalCheckFailed en índice 0 + TransactionConflict en índice 3 -> StateOrVersionConflict (1 llamada, 0 esperas)
        calls.set(0);
        sleeps.set(0);
        DynamoReservationWriter retryingMixedCancel2 =
                writerReturningWithRetries(txCanceled("ConditionalCheckFailed", "None", "None", "TransactionConflict", "None"), 3, calls, sleeps);
        assertInstanceOf(
                ReservationWriter.CancelOutcome.StateOrVersionConflict.class,
                retryingMixedCancel2.cancel(cancelled, 1L, T0.plusSeconds(10), UUID.randomUUID(), cancelRecord, List.of()));
        assertEquals(1, calls.get());
        assertEquals(0, sleeps.get());

        // TX-EXP: mezcla ConditionalCheckFailed en índice 0 + TransactionConflict en índice 1 -> AlreadyClosedOrModified (1 llamada, 0 esperas)
        calls.set(0);
        sleeps.set(0);
        DynamoReservationWriter retryingMixedExp1 =
                writerReturningWithRetries(txCanceled("ConditionalCheckFailed", "TransactionConflict", "None", "None"), 3, calls, sleeps);
        assertInstanceOf(
                ReservationWriter.ExpireOutcome.AlreadyClosedOrModified.class,
                retryingMixedExp1.expireForSweep(expired, 1L, List.of()));
        assertEquals(1, calls.get());
        assertEquals(0, sleeps.get());

        // TX-EXP: mezcla TransactionConflict en índice 2 + ConditionalCheckFailed en índice 1 -> BrokenHoldInvariant (1 llamada, 0 esperas)
        calls.set(0);
        sleeps.set(0);
        DynamoReservationWriter retryingMixedExp2 =
                writerReturningWithRetries(txCanceled("None", "ConditionalCheckFailed", "TransactionConflict", "None"), 3, calls, sleeps);
        assertInstanceOf(
                ReservationWriter.ExpireOutcome.BrokenHoldInvariant.class,
                retryingMixedExp2.expire(expired, 1L, List.of()));
        assertEquals(1, calls.get());
        assertEquals(0, sleeps.get());
    }

    private static DynamoReservationWriter writerReturningWithRetries(
            TransactionCanceledException failure, int maxRetries, AtomicInteger calls, AtomicInteger sleeps) {
        DynamoDbClient stub = stubDynamo(req -> {
            calls.incrementAndGet();
            throw failure;
        });
        return new DynamoReservationWriter(
                stub, "urbanmove-reservations", ENVELOPES, maxRetries, ms -> sleeps.incrementAndGet());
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
        return new DynamoReservationWriter(stub, "urbanmove-reservations", ENVELOPES, 0, ms -> {});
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
