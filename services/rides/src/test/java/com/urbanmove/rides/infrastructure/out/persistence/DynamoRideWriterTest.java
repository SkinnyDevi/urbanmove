package com.urbanmove.rides.infrastructure.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.rides.architecture.model.TransitionResult;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.ActiveRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.FinishedRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.Ride;
import com.urbanmove.rides.architecture.model.ride.lifecycle.RideChange;
import com.urbanmove.rides.architecture.model.ride.lifecycle.RideDetails;
import com.urbanmove.rides.architecture.model.ride.pricing.RidePricingRegistry;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import com.urbanmove.rides.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.rides.architecture.ports.out.persistence.RideWriter;
import com.urbanmove.rides.infrastructure.out.events.EventEnvelopes;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.IdempotentParameterMismatchException;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.TransactionInProgressException;

/** Pruebas unitarias de `DynamoRideWriter`: prioridad de `CancellationReasons` y reintentos con `clientRequestToken`. */
class DynamoRideWriterTest {

    private static final Instant T0 = Instant.parse("2026-11-15T09:05:00.000Z");
    private static final int MAX_RETRIES = 2;
    private static final String OK = "None";
    private static final String CHECK_FAILED = "ConditionalCheckFailed";
    private static final String CONFLICT = "TransactionConflict";

    @Test
    void startTranslatesConditionalFailuresInPriorityOrder() {
        assertStart(RideWriter.StartOutcome.IdempotencyKeyConflict.class,
                OK, CHECK_FAILED, CHECK_FAILED, CHECK_FAILED);
        assertStart(RideWriter.StartOutcome.VehicleRideConflict.class,
                OK, CHECK_FAILED, CHECK_FAILED, OK);
        assertStart(RideWriter.StartOutcome.UserRideConflict.class,
                OK, OK, CHECK_FAILED, OK);
    }

    @Test
    void startPrefersConditionalFailureOverTransactionConflictWithoutRetrying() {
        assertStart(RideWriter.StartOutcome.IdempotencyKeyConflict.class, CONFLICT, OK, OK, CHECK_FAILED);
        assertStart(RideWriter.StartOutcome.VehicleRideConflict.class, OK, CHECK_FAILED, CONFLICT, OK);
        assertStart(RideWriter.StartOutcome.UserRideConflict.class, OK, CONFLICT, CHECK_FAILED, OK);
    }

    @Test
    void finishPrefersConditionalFailureOverTransactionConflictWithoutRetrying() {
        assertFinish(RideWriter.FinishOutcome.IdempotencyKeyConflict.class, CHECK_FAILED, CONFLICT, OK, CHECK_FAILED);
        assertFinish(RideWriter.FinishOutcome.VersionConflict.class, CHECK_FAILED, CONFLICT, CONFLICT, OK);
        assertFinish(RideWriter.FinishOutcome.ConcurrentConflict.class, OK, CHECK_FAILED, CONFLICT, OK);
    }

    @Test
    void retriesPureTransactionConflictWithFreshTokenUntilSuccessOrExhaustion() {
        RecordingDynamo recovering = new RecordingDynamo(call -> call == 1 ? canceled(CONFLICT, OK, OK, OK) : null);
        assertInstanceOf(RideWriter.StartOutcome.Created.class, start(recovering));
        assertEquals(2, recovering.tokens().size());
        assertEquals(2, new HashSet<>(recovering.tokens()).size(),
                "A canceled transaction must be retried with a fresh clientRequestToken");

        RecordingDynamo exhaustedStart = new RecordingDynamo(call -> canceled(OK, CONFLICT, OK, OK));
        assertInstanceOf(RideWriter.StartOutcome.ConcurrentConflict.class, start(exhaustedStart));
        assertEquals(MAX_RETRIES + 1, exhaustedStart.requests.size());

        RecordingDynamo exhaustedFinish = new RecordingDynamo(call -> canceled(CONFLICT, OK, OK, OK));
        assertInstanceOf(RideWriter.FinishOutcome.ConcurrentConflict.class, finish(exhaustedFinish));
        assertEquals(MAX_RETRIES + 1, exhaustedFinish.requests.size());
    }

    @Test
    void retriesTransactionInProgressWithSameTokenUntilSuccessOrExhaustion() {
        RecordingDynamo recovering = new RecordingDynamo(call -> call == 1 ? inProgress() : null);
        assertInstanceOf(RideWriter.StartOutcome.Created.class, start(recovering));
        assertEquals(2, recovering.requests.size());
        assertNotNull(recovering.tokens().getFirst());
        assertEquals(recovering.requests.get(0), recovering.requests.get(1),
                "TransactionInProgress must be retried with the exact same request and token");

        RecordingDynamo exhaustedStart = new RecordingDynamo(call -> inProgress());
        assertInstanceOf(RideWriter.StartOutcome.ConcurrentConflict.class, start(exhaustedStart));
        assertEquals(MAX_RETRIES + 1, exhaustedStart.requests.size());
        assertEquals(1, new HashSet<>(exhaustedStart.tokens()).size());

        RecordingDynamo exhaustedFinish = new RecordingDynamo(call -> inProgress());
        assertInstanceOf(RideWriter.FinishOutcome.ConcurrentConflict.class, finish(exhaustedFinish));
        assertEquals(1, new HashSet<>(exhaustedFinish.tokens()).size());
    }

    @Test
    void propagatesUnexpectedFailuresWithoutRetrying() {
        RecordingDynamo mismatch = new RecordingDynamo(
                call -> IdempotentParameterMismatchException.builder().message("mismatch").build());
        assertThrows(IdempotentParameterMismatchException.class, () -> start(mismatch));
        assertEquals(1, mismatch.requests.size());

        RecordingDynamo validation = new RecordingDynamo(call -> canceled("ValidationError", OK, OK, OK));
        assertThrows(TransactionCanceledException.class, () -> finish(validation));
        assertEquals(1, validation.requests.size());
    }

    private static void assertStart(Class<? extends RideWriter.StartOutcome> expected, String... codes) {
        RecordingDynamo dynamo = new RecordingDynamo(call -> canceled(codes));
        assertInstanceOf(expected, start(dynamo));
        assertEquals(1, dynamo.requests.size(), "A definitive conditional failure must not be retried");
    }

    private static void assertFinish(Class<? extends RideWriter.FinishOutcome> expected, String... codes) {
        RecordingDynamo dynamo = new RecordingDynamo(call -> canceled(codes));
        assertInstanceOf(expected, finish(dynamo));
        assertEquals(1, dynamo.requests.size(), "A definitive conditional failure must not be retried");
    }

    private static RideWriter.StartOutcome start(RecordingDynamo dynamo) {
        ActiveRide active = activeRide();
        return writer(dynamo).start(
                active,
                UUID.randomUUID(),
                new IdempotencyStore.IdempotencyRecord("START_RIDE", "fp", active.rideId()),
                List.of(),
                T0);
    }

    private static RideWriter.FinishOutcome finish(RecordingDynamo dynamo) {
        ActiveRide active = activeRide();
        TransitionResult<RideChange<FinishedRide>, Ride.Action> result = active.finish(
                new ZoneId("mesa-y-lopez"),
                Optional.empty(),
                T0.plusSeconds(600),
                RidePricingRegistry.defaultRegistry().forType(active.vehicleType()));
        if (!(result instanceof TransitionResult.Transitioned<RideChange<FinishedRide>, Ride.Action>(
                RideChange<FinishedRide> transitioned))) {
            throw new AssertionError("An active ride must be finishable");
        }
        return writer(dynamo).finish(
                transitioned.ride(),
                active.version(),
                UUID.randomUUID(),
                new IdempotencyStore.IdempotencyRecord("FINISH_RIDE", "fp", active.rideId()),
                List.of(),
                T0.plusSeconds(600));
    }

    private static DynamoRideWriter writer(RecordingDynamo dynamo) {
        return new DynamoRideWriter(
                dynamo.client(), RidesTable.TABLE_NAME, new EventEnvelopes(new ObjectMapper()), MAX_RETRIES, ms -> {});
    }

    private static ActiveRide activeRide() {
        return ActiveRide.start(new RideDetails(
                new RideId("ride-0001"),
                new VehicleId("veh-0042"),
                VehicleType.BIKE,
                new UserId("usr-0007"),
                Optional.empty(),
                new ZoneId("tafira"),
                T0)).ride();
    }

    private static RuntimeException canceled(String... codes) {
        List<CancellationReason> reasons = Arrays.stream(codes)
                .map(code -> CancellationReason.builder().code(code).build())
                .toList();
        return TransactionCanceledException.builder().cancellationReasons(reasons).build();
    }

    private static RuntimeException inProgress() {
        return TransactionInProgressException.builder().message("in progress").build();
    }

    /** Doble de DynamoDB que registra cada petición y falla según el número de llamada (`null` = éxito). */
    private static class RecordingDynamo {

        private final List<TransactWriteItemsRequest> requests = new ArrayList<>();
        private final IntFunction<RuntimeException> failureByCall;

        private RecordingDynamo(IntFunction<RuntimeException> failureByCall) {
            this.failureByCall = failureByCall;
        }

        private List<String> tokens() {
            return requests.stream().map(TransactWriteItemsRequest::clientRequestToken).toList();
        }

        private DynamoDbClient client() {
            return (DynamoDbClient) Proxy.newProxyInstance(
                    DynamoDbClient.class.getClassLoader(),
                    new Class<?>[] {DynamoDbClient.class},
                    (proxy, method, args) -> {
                        if (!"transactWriteItems".equals(method.getName())
                                || !(args[0] instanceof TransactWriteItemsRequest request)) {
                            throw new UnsupportedOperationException(method.getName());
                        }
                        requests.add(request);
                        RuntimeException failure = failureByCall.apply(requests.size());
                        if (failure != null) {
                            throw failure;
                        }
                        return TransactWriteItemsResponse.builder().build();
                    });
        }
    }
}
