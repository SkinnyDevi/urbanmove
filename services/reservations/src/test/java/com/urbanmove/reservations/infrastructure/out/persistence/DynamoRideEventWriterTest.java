package com.urbanmove.reservations.infrastructure.out.persistence;

import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.EXP;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.T0;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.describe;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.outgoing;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.rideEventWriter;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.sampleActive;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.stubDynamo;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.stubFailing;
import static com.urbanmove.reservations.infrastructure.out.persistence.PersistenceStubs.txCanceled;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ConvertedReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.DomainEvent;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationDetails;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideEventWriter;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedEffect;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedPlan;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.TransactionInProgressException;

/** Tests unitarios de `DynamoRideEventWriter`: orden de los ítems, qué significa cada fallo y respaldo de RideFinished. */
final class DynamoRideEventWriterTest {

    @Test
    void retriesTransactionConflictThreeTimesAndRethrowsIt() {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger sleeps = new AtomicInteger();
        DynamoDbClient stub = stubDynamo(req -> {
            calls.incrementAndGet();
            throw txCanceled("TransactionConflict", "None", "None", "None", "None", "None");
        });
        RideEventWriter writer = rideEventWriter(stub, 3, ms -> sleeps.incrementAndGet());

        // En TX-RIDE-STARTED tras agotar reintentos relanza TransactionCanceledException (sin ACK en SQS)
        RideStartedPlan plan = new RideStartedPlan(
                UUID.randomUUID(), T0, Optional.empty(), Optional.empty(), List.of());
        assertThrows(TransactionCanceledException.class, () -> writer.applyRideStarted(plan));
        assertEquals(4, calls.get());
        assertEquals(3, sleeps.get());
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

        RideEventWriter writer = rideEventWriter(stub, 3, ms -> {});
        assertInstanceOf(
                RideEventWriter.RideFinishedOutcome.MarkerOwnedByOtherRide.class,
                writer.applyRideFinished(
                        UUID.randomUUID(), new RideId("ride-1"), new VehicleId("veh-1"), T0, T0));

        assertEquals(2, capturedSecondTxSize.get());

        // Transacción completa sin conflicto -> MarkerReleasedOrAbsent
        RideEventWriter okWriter = rideEventWriter(
                stubDynamo(req -> TransactWriteItemsResponse.builder().build()), 3, ms -> {});
        assertInstanceOf(
                RideEventWriter.RideFinishedOutcome.MarkerReleasedOrAbsent.class,
                okWriter.applyRideFinished(
                        UUID.randomUUID(), new RideId("ride-2"), new VehicleId("veh-2"), T0, T0));
    }

    @Test
    void rideStartedReadsEachFailedItemAsItsOwnOutcomeAndRethrowsTheOutboxOnes() {
        RideStartedPlan plan = fullPlan();
        String[] outcomes = {
            "Duplicate", "ActiveRideMarkerConflict", "ActiveRideMarkerConflict",
            "HoldStateConflict",
            "HoldStateConflict", "HoldStateConflict", "HoldStateConflict",
            "HoldStateConflict", "HoldStateConflict", "HoldStateConflict", "rethrown",
            "HoldStateConflict", "HoldStateConflict", "HoldStateConflict", "rethrown"
        };
        for (int failed = 0; failed < outcomes.length; failed++) {
            String[] codes = new String[outcomes.length];
            Arrays.fill(codes, "None");
            codes[failed] = "ConditionalCheckFailed";
            assertEquals(outcomes[failed], outcomeOf(plan, codes), "Failed item " + failed);
        }

        // Varios fallos a la vez: duplicado > marcador > candados, también por delante de un conflicto o del outbox
        String[] codes = new String[outcomes.length];
        Arrays.fill(codes, "ConditionalCheckFailed");
        assertEquals("Duplicate", outcomeOf(plan, codes));
        codes[0] = "TransactionConflict";
        assertEquals("ActiveRideMarkerConflict", outcomeOf(plan, codes));
        Arrays.fill(codes, 0, 10, "TransactionConflict");
        assertEquals("HoldStateConflict", outcomeOf(plan, codes));
    }

    @Test
    void rideStartedSendsItsItemsInOrderWithTheirConditions() {
        AtomicReference<TransactWriteItemsRequest> sent = new AtomicReference<>();
        rideEventWriter(stubDynamo(req -> {
            sent.set(req);
            return TransactWriteItemsResponse.builder().build();
        })).applyRideStarted(fullPlan());

        String closes = " IF attribute_exists(pk) AND #status = :active AND version = :expected {:active=ACTIVE, :expected=";
        String releases = " IF attribute_not_exists(pk) OR reservationId = :resId {:resId=res-1}";
        assertEquals(
                List.of(
                        "PUT PROCESSED#33333333-3333-4333-8333-333333333333 IF attribute_not_exists(pk) {}",
                        "PUT VEHICLE#veh-1#RIDE IF attribute_not_exists(pk) OR startedAt < :startedAt"
                                + " {:startedAt=2026-11-15T09:00:00.000Z}",
                        "CHECK RIDE_ENDED#ride-1 IF attribute_not_exists(pk) {}",
                        "CHECK VEHICLE#veh-1#HOLD IF attribute_not_exists(pk) {}",
                        "PUT RESERVATION#res-1" + closes + "1}",
                        "DELETE VEHICLE#veh-1#HOLD" + releases,
                        "DELETE USER#usr-1#HOLD" + releases,
                        "PUT RESERVATION#res-1" + closes + "2}",
                        "DELETE VEHICLE#veh-1#HOLD" + releases,
                        "DELETE USER#usr-1#HOLD" + releases,
                        "PUT OUTBOX#11111111-1111-4111-8111-111111111111 IF attribute_not_exists(pk) {}",
                        "PUT RESERVATION#res-1" + closes + "3}",
                        "DELETE VEHICLE#veh-1#HOLD" + releases,
                        "DELETE USER#usr-1#HOLD" + releases,
                        "PUT OUTBOX#22222222-2222-4222-8222-222222222222 IF attribute_not_exists(pk) {}"),
                describe(sent.get()));
    }

    @Test
    void rideFinishedSendsItsItemsInOrderAndKeepsTheTombstoneSevenDays() {
        List<TransactWriteItemsRequest> sent = new ArrayList<>();
        RideEventWriter writer = rideEventWriter(stubDynamo(req -> {
            sent.add(req);
            if (sent.size() == 1) {
                throw txCanceled("None", "None", "ConditionalCheckFailed");
            }
            throw txCanceled("ConditionalCheckFailed", "None");
        }));

        assertInstanceOf(
                RideEventWriter.RideFinishedOutcome.Duplicate.class,
                writer.applyRideFinished(
                        UUID.fromString("33333333-3333-4333-8333-333333333333"), new RideId("ride-1"), new VehicleId("veh-1"), T0, T0));

        List<String> full = List.of(
                "PUT PROCESSED#33333333-3333-4333-8333-333333333333 IF attribute_not_exists(pk) {}",
                "PUT RIDE_ENDED#ride-1 IF null {}",
                "DELETE VEHICLE#veh-1#RIDE IF attribute_not_exists(pk) OR rideId = :rideId {:rideId=ride-1}");
        assertEquals(List.of(full, full.subList(0, 2)), sent.stream().map(req -> describe(req)).toList());
        assertEquals(
                Long.toString(T0.plus(Duration.ofDays(7)).getEpochSecond()),
                sent.getFirst().transactItems().get(1).put().item().get("expiresAt").n());
    }

    @Test
    void exhaustedTransactionInProgressIsPropagatedSoThatSqsRetries() {
        RideEventWriter writer = rideEventWriter(
                stubFailing(TransactionInProgressException.builder().message("in progress").build()));
        assertThrows(TransactionInProgressException.class, () -> writer.applyRideStarted(fullPlan()));
        assertThrows(
                TransactionInProgressException.class,
                () -> writer.applyRideFinished(UUID.randomUUID(), new RideId("ride-1"), new VehicleId("veh-1"), T0, T0));
    }

    private static String outcomeOf(RideStartedPlan plan, String... codes) {
        try {
            return rideEventWriter(stubFailing(txCanceled(codes))).applyRideStarted(plan).getClass().getSimpleName();
        } catch (TransactionCanceledException _) {
            return "rethrown";
        }
    }

    /** Plan con todas las partes posibles: marcador, guarda de candado y un efecto de cada tipo. */
    private static RideStartedPlan fullPlan() {
        ReservationDetails details = sampleActive().details();
        RideId rideId = new RideId("ride-1");
        return new RideStartedPlan(
                UUID.fromString("33333333-3333-4333-8333-333333333333"),
                T0,
                Optional.of(new RideStartedPlan.ActiveRideWrite(
                        details.vehicleId(), rideId, details.userId(), T0, T0.plus(Duration.ofHours(24)))),
                Optional.of(details.vehicleId()),
                List.of(
                        new RideStartedEffect.ConvertReservation(new ConvertedReservation(details, 2L, T0, rideId), 1L),
                        new RideStartedEffect.CompensateReservation(
                                new CancelledReservation(details, 3L, T0, Optional.empty()),
                                2L,
                                outgoing("11111111-1111-4111-8111-111111111111", new DomainEvent.VehicleReserved(details, T0))),
                        new RideStartedEffect.ExpireReservation(
                                new ExpiredReservation(details, 4L, EXP),
                                3L,
                                outgoing("22222222-2222-4222-8222-222222222222", new DomainEvent.ReservationExpired(details, EXP, EXP)))));
    }
}
