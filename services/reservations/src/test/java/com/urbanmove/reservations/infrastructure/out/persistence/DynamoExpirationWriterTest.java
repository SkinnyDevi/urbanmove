package com.urbanmove.reservations.infrastructure.out.persistence;

import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.EXP;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.T0;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.describe;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.expirationCandidates;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.expirationWriter;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.outgoing;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.sampleActive;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.stubDynamo;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.stubFailing;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.txCanceled;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.DomainEvent;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationDetails;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationWindow;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationCandidates;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationWriter;
import com.urbanmove.reservations.architecture.usecases.expiration.SweepBudget;
import com.urbanmove.reservations.infrastructure.aws.AwsClients;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemResponse;

/** Tests unitarios de `DynamoExpirationWriter`: orden de los ítems, prioridades de índices y plazos del barrido. */
final class DynamoExpirationWriterTest {

    @Test
    void expireDistinguishesAlreadyClosedFromBrokenHoldInvariant() {
        ExpiredReservation expired = new ExpiredReservation(
                new ReservationDetails(
                        new ReservationId("res-1"), new VehicleId("veh-1"), VehicleType.SCOOTER, new UserId("usr-1"), new ZoneId("tafira"),
                        new ReservationWindow(T0, EXP), UUID.randomUUID()),
                2L, EXP);
        List<EventDispatcher.OutgoingEvent> events = List.of(new EventDispatcher.OutgoingEvent(
                UUID.randomUUID(),
                expired.originCorrelationId(),
                new DomainEvent.ReservationExpired(expired.details(), EXP, EXP)));

        // Índice 0 -> AlreadyClosedOrModified
        assertInstanceOf(
                ExpirationWriter.ExpireOutcome.AlreadyClosedOrModified.class,
                expirationWriter(stubFailing(txCanceled("ConditionalCheckFailed", "None", "None", "None")))
                        .expire(expired, 1L, events));

        // Índice 0 OK, índice 1 falla -> BrokenHoldInvariant
        assertInstanceOf(
                ExpirationWriter.ExpireOutcome.BrokenHoldInvariant.class,
                expirationWriter(stubFailing(txCanceled("None", "ConditionalCheckFailed", "None", "None")))
                        .expire(expired, 1L, events));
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

        ExpirationWriter writer = expirationWriter(stub, 3, ms -> sleeps.incrementAndGet());
        ActiveReservation active = sampleActive();
        ExpiredReservation expired = new ExpiredReservation(
                new ReservationDetails(
                        active.reservationId(), active.vehicleId(), active.vehicleType(), active.userId(), active.zoneId(),
                        new ReservationWindow(active.reservedAt(), active.expiresAt()), active.originCorrelationId()),
                2L, active.expiresAt());

        // 1. expireForSweep NO reintenta conflictos y aplica SWEEP_TX_TIMEOUT (500 ms)
        assertInstanceOf(
                ExpirationWriter.ExpireOutcome.ConcurrentConflict.class,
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
        ExpirationCandidates reader = expirationCandidates(stub);
        reader.findExpiredActiveCandidates(EXP, 50, Optional.empty());
        assertEquals(
                Optional.of(AwsClients.SWEEP_QUERY_TIMEOUT),
                queryRequest.get().overrideConfiguration().flatMap(c -> c.apiCallTimeout()));

        // 4. Demostración matemática de cota superior del servidor < HTTP_TIMEOUT de Lambda (3000 ms)
        Duration worstCaseAfterTx = AwsClients.SWEEP_QUARANTINE_TIMEOUT.compareTo(AwsClients.SWEEP_DISPATCH_TIMEOUT) >= 0
                ? AwsClients.SWEEP_QUARANTINE_TIMEOUT
                : AwsClients.SWEEP_DISPATCH_TIMEOUT;
        Duration worstCasePerCandidate = AwsClients.SWEEP_TX_TIMEOUT.plus(worstCaseAfterTx);
        assertEquals(SweepBudget.DEFAULT_WORST_CASE_PER_PAGE, AwsClients.SWEEP_QUERY_TIMEOUT);
        assertEquals(SweepBudget.DEFAULT_WORST_CASE_PER_CANDIDATE, worstCasePerCandidate);
        Duration lambdaDefaultHttpTimeout = Duration.ofMillis(3_000);
        // Antes de cada página/candidato se exige now < deadline - worstCase, por lo que el peor caso total <= deadline
        assertTrue(
                SweepBudget.DEFAULT_TIME_BUDGET.compareTo(lambdaDefaultHttpTimeout) < 0,
                "Server sweep worst case " + SweepBudget.DEFAULT_TIME_BUDGET
                        + " must be strictly below Lambda HTTP_TIMEOUT " + lambdaDefaultHttpTimeout);
    }

    @Test
    void translatesConditionalCheckFailedBeforeTransactionConflictWhenReasonsAreMixedN1() {
        ActiveReservation active = sampleActive();
        ExpiredReservation expired = new ExpiredReservation(
                new ReservationDetails(
                        active.reservationId(), active.vehicleId(), active.vehicleType(), active.userId(), active.zoneId(),
                        new ReservationWindow(T0, EXP), active.originCorrelationId()),
                2L, EXP);
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger sleeps = new AtomicInteger();

        // TX-EXP: mezcla ConditionalCheckFailed en índice 0 + TransactionConflict en índice 1 -> AlreadyClosedOrModified (1 llamada, 0 esperas)
        ExpirationWriter retryingMixedExp1 =
                expirationWriter(stubFailing(txCanceled("ConditionalCheckFailed", "TransactionConflict", "None", "None"), calls), 3, ms -> sleeps.incrementAndGet());
        assertInstanceOf(
                ExpirationWriter.ExpireOutcome.AlreadyClosedOrModified.class,
                retryingMixedExp1.expireForSweep(expired, 1L, List.of()));
        assertEquals(1, calls.get());
        assertEquals(0, sleeps.get());

        // TX-EXP: mezcla TransactionConflict en índice 2 + ConditionalCheckFailed en índice 1 -> BrokenHoldInvariant (1 llamada, 0 esperas)
        calls.set(0);
        sleeps.set(0);
        ExpirationWriter retryingMixedExp2 =
                expirationWriter(stubFailing(txCanceled("None", "ConditionalCheckFailed", "TransactionConflict", "None"), calls), 3, ms -> sleeps.incrementAndGet());
        assertInstanceOf(
                ExpirationWriter.ExpireOutcome.BrokenHoldInvariant.class,
                retryingMixedExp2.expire(expired, 1L, List.of()));
        assertEquals(1, calls.get());
        assertEquals(0, sleeps.get());
    }

    @Test
    void expireAndSweepSendTheSameItemsInTheOrderTheFailuresAreReadIn() {
        List<List<String>> sent = new ArrayList<>();
        ExpirationWriter writer = expirationWriter(stubDynamo(req -> {
            sent.add(describe(req));
            return TransactWriteItemsResponse.builder().build();
        }));
        ExpiredReservation expired = new ExpiredReservation(sampleActive().details(), 2L, EXP);
        List<EventDispatcher.OutgoingEvent> events = List.of(
                outgoing("11111111-1111-4111-8111-111111111111", new DomainEvent.ReservationExpired(expired.details(), EXP, EXP)));

        assertInstanceOf(ExpirationWriter.ExpireOutcome.Expired.class, writer.expire(expired, 1L, events));
        assertInstanceOf(ExpirationWriter.ExpireOutcome.Expired.class, writer.expireForSweep(expired, 1L, events));

        List<String> expected = List.of(
                "PUT RESERVATION#res-1 IF attribute_exists(pk) AND #status = :active AND version = :expected"
                        + " {:active=ACTIVE, :expected=1}",
                "DELETE VEHICLE#veh-1#HOLD IF attribute_not_exists(pk) OR reservationId = :resId {:resId=res-1}",
                "DELETE USER#usr-1#HOLD IF attribute_not_exists(pk) OR reservationId = :resId {:resId=res-1}",
                "PUT OUTBOX#11111111-1111-4111-8111-111111111111 IF attribute_not_exists(pk) {}");
        assertEquals(List.of(expected, expected), sent);
    }

    @Test
    void timeoutIsAConcurrentConflictOnlyDuringTheSweep() {
        ExpiredReservation expired = new ExpiredReservation(sampleActive().details(), 2L, EXP);
        List<RuntimeException> timeouts =
                List.of(ApiCallTimeoutException.create(500), ApiCallAttemptTimeoutException.create(500));
        for (RuntimeException timeout : timeouts) {
            AtomicInteger calls = new AtomicInteger();
            ExpirationWriter writer = expirationWriter(stubFailing(timeout, calls), 3, ms -> {});
            assertInstanceOf(
                    ExpirationWriter.ExpireOutcome.ConcurrentConflict.class,
                    writer.expireForSweep(expired, 1L, List.of()));
            assertEquals(1, calls.get());
            assertThrows(timeout.getClass(), () -> writer.expire(expired, 1L, List.of()));
        }
    }
}
