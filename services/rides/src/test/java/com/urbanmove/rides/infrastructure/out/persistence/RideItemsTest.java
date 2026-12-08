package com.urbanmove.rides.infrastructure.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.rides.architecture.model.TransitionResult;
import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.Ride;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.RidePricingRegistry;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import com.urbanmove.rides.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.rides.architecture.ports.out.persistence.RideWriter;
import com.urbanmove.rides.infrastructure.out.events.EventEnvelopes;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Pruebas unitarias del mapeo DynamoDB (`RideItems`) y traducción de `CancellationReasons` en `DynamoRideWriter`. */
final class RideItemsTest {

    private static final Instant T0 = Instant.parse("2026-11-15T09:05:00.000Z");

    @Test
    void activeProjectsToGsi1AndGsi2WhileFinishedRemovesGsi1() {
        Ride.Active active = Ride.start(
                new RideId("ride-0456"),
                new VehicleId("veh-0042"),
                VehicleType.SCOOTER,
                new UserId("usr-0007"),
                Optional.of(new ReservationId("res-0123")),
                new ZoneId("tafira"),
                T0).ride();

        Map<String, AttributeValue> activeItem = RideItems.toItem(active);
        assertEquals("STATUS#ACTIVE", activeItem.get(RidesTable.GSI1_PK).s());
        assertEquals("USER#usr-0007", activeItem.get(RidesTable.GSI2_PK).s());
        assertEquals(active, RideItems.fromItem(activeItem));

        var transitioned = assertInstanceOf(
                TransitionResult.Transitioned.class,
                active.finish(
                        new ZoneId("mesa-y-lopez"),
                        Optional.of(new DistanceKm(new BigDecimal("6.4"))),
                        T0.plusSeconds(1350),
                        RidePricingRegistry.defaultRegistry().forType(VehicleType.SCOOTER)));
        @SuppressWarnings("unchecked")
        Ride.Finished finished = ((Ride.Transitioned<Ride.Finished>) transitioned.value()).ride();

        Map<String, AttributeValue> finishedItem = RideItems.toItem(finished);
        assertFalse(finishedItem.containsKey(RidesTable.GSI1_PK));
        assertFalse(finishedItem.containsKey(RidesTable.GSI1_SK));
        assertEquals("USER#usr-0007", finishedItem.get(RidesTable.GSI2_PK).s());
        assertEquals(finished, RideItems.fromItem(finishedItem));
    }

    @Test
    void writerMapsCancellationReasonIndicesAndRetriesTransactionConflict() {
        Ride.Active active = Ride.start(
                new RideId("ride-0001"),
                new VehicleId("veh-0042"),
                VehicleType.BIKE,
                new UserId("usr-0007"),
                Optional.empty(),
                new ZoneId("tafira"),
                T0).ride();
        IdempotencyStore.IdempotencyRecord record =
                new IdempotencyStore.IdempotencyRecord("START_RIDE", "fp", active.rideId());

        // Índice 2 -> UserRideConflict
        DynamoRideWriter userConflictWriter = new DynamoRideWriter(
                failingClient(reasons("None", "None", "ConditionalCheckFailed", "None")),
                RidesTable.TABLE_NAME,
                new EventEnvelopes(new ObjectMapper()),
                0,
                ms -> {});
        assertInstanceOf(
                RideWriter.StartOutcome.UserRideConflict.class,
                userConflictWriter.start(active, UUID.randomUUID(), record, List.of(), T0));

        // Índice 1 -> VehicleRideConflict
        DynamoRideWriter vehicleConflictWriter = new DynamoRideWriter(
                failingClient(reasons("None", "ConditionalCheckFailed", "None", "None")),
                RidesTable.TABLE_NAME,
                new EventEnvelopes(new ObjectMapper()),
                0,
                ms -> {});
        assertInstanceOf(
                RideWriter.StartOutcome.VehicleRideConflict.class,
                vehicleConflictWriter.start(active, UUID.randomUUID(), record, List.of(), T0));

        // TransactionConflict se reintenta y triunfa en el 2º intento
        AtomicInteger attempts = new AtomicInteger();
        DynamoDbClient flaky = (DynamoDbClient) Proxy.newProxyInstance(
                DynamoDbClient.class.getClassLoader(),
                new Class<?>[] {DynamoDbClient.class},
                (proxy, method, args) -> {
                    if ("transactWriteItems".equals(method.getName())) {
                        if (attempts.incrementAndGet() == 1) {
                            throw TransactionCanceledException.builder()
                                    .cancellationReasons(reasons("TransactionConflict", "None", "None", "None"))
                                    .build();
                        }
                        return TransactWriteItemsResponse.builder().build();
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        DynamoRideWriter retrying = new DynamoRideWriter(
                flaky, RidesTable.TABLE_NAME, new EventEnvelopes(new ObjectMapper()), 2, ms -> {});
        assertInstanceOf(
                RideWriter.StartOutcome.Created.class,
                retrying.start(active, UUID.randomUUID(), record, List.of(), T0));
        assertTrue(attempts.get() == 2);
    }

    private static DynamoDbClient failingClient(List<CancellationReason> reasons) {
        return (DynamoDbClient) Proxy.newProxyInstance(
                DynamoDbClient.class.getClassLoader(),
                new Class<?>[] {DynamoDbClient.class},
                (proxy, method, args) -> {
                    if ("transactWriteItems".equals(method.getName())) {
                        throw TransactionCanceledException.builder().cancellationReasons(reasons).build();
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static List<CancellationReason> reasons(String... codes) {
        return java.util.Arrays.stream(codes)
                .map(code -> CancellationReason.builder().code(code).build())
                .toList();
    }
}
