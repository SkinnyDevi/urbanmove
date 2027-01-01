package com.urbanmove.reservations.infrastructure.out.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.DomainEvent;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationDetails;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationWindow;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationCandidates;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationWriter;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideEventWriter;
import com.urbanmove.reservations.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionItems;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.LongConsumer;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Cliente DynamoDB simulado y adaptadores bajo prueba de los tests de persistencia. */
final class PersistenceStubs {

    static final Instant T0 = Instant.parse("2026-11-15T09:00:00.000Z");
    static final Instant EXP = Instant.parse("2026-11-15T09:15:00.000Z");

    private static final String TABLE = "urbanmove-reservations";
    private static final TransactionItems ITEMS = new TransactionItems(TABLE, new EventEnvelopes(new ObjectMapper()));

    private PersistenceStubs() {
    }

    static ReservationWriter reservationWriter(DynamoDbClient dynamo) {
        return reservationWriter(dynamo, 0, ms -> {});
    }

    static ReservationWriter reservationWriter(DynamoDbClient dynamo, int maxRetries, LongConsumer sleeper) {
        return new DynamoReservationWriter(dynamo, TABLE, ITEMS, maxRetries, sleeper);
    }

    static ExpirationWriter expirationWriter(DynamoDbClient dynamo) {
        return expirationWriter(dynamo, 0, ms -> {});
    }

    static ExpirationWriter expirationWriter(DynamoDbClient dynamo, int maxRetries, LongConsumer sleeper) {
        return new DynamoExpirationWriter(dynamo, TABLE, ITEMS, maxRetries, sleeper);
    }

    static RideEventWriter rideEventWriter(DynamoDbClient dynamo) {
        return rideEventWriter(dynamo, 0, ms -> {});
    }

    static RideEventWriter rideEventWriter(DynamoDbClient dynamo, int maxRetries, LongConsumer sleeper) {
        return new DynamoRideEventWriter(dynamo, TABLE, ITEMS, maxRetries, sleeper);
    }

    static ExpirationCandidates expirationCandidates(DynamoDbClient dynamo) {
        return new DynamoExpirationCandidates(dynamo, TABLE);
    }

    static ActiveReservation sampleActive() {
        return new ActiveReservation(
                new ReservationDetails(
                        new ReservationId("res-1"), new VehicleId("veh-1"), VehicleType.SCOOTER, new UserId("usr-1"), new ZoneId("tafira"),
                        new ReservationWindow(T0, EXP), UUID.randomUUID()),
                1L);
    }

    static EventDispatcher.OutgoingEvent outgoing(String eventId, DomainEvent event) {
        return new EventDispatcher.OutgoingEvent(UUID.fromString(eventId), UUID.randomUUID(), event);
    }

    static DynamoDbClient stubFailing(RuntimeException failure) {
        return stubFailing(failure, new AtomicInteger());
    }

    static DynamoDbClient stubFailing(RuntimeException failure, AtomicInteger calls) {
        return stubDynamo(req -> {
            calls.incrementAndGet();
            throw failure;
        });
    }

    static DynamoDbClient stubDynamo(Function<TransactWriteItemsRequest, TransactWriteItemsResponse> handler) {
        return (DynamoDbClient) Proxy.newProxyInstance(
                DynamoDbClient.class.getClassLoader(),
                new Class<?>[] {DynamoDbClient.class},
                (proxy, method, args) -> {
                    if ("transactWriteItems".equals(method.getName())) {
                        return handler.apply((TransactWriteItemsRequest) args[0]);
                    }
                    throw new UnsupportedOperationException("Unexpected DynamoDB method: " + method.getName());
                });
    }

    static TransactionCanceledException txCanceled(String... codes) {
        List<CancellationReason> reasons = Arrays.stream(codes)
                .map(code -> CancellationReason.builder().code(code).build())
                .toList();
        return TransactionCanceledException.builder()
                .message("Transaction cancelled")
                .cancellationReasons(reasons)
                .build();
    }

    /** Operación, clave, condición y valores de cada ítem, en el orden en que van en la transacción. */
    static List<String> describe(TransactWriteItemsRequest request) {
        return request.transactItems().stream().map(PersistenceStubs::describe).toList();
    }

    private static String describe(TransactWriteItem item) {
        if (item.put() != null) {
            return describe("PUT", item.put().item(), item.put().conditionExpression(), item.put().expressionAttributeValues());
        }
        if (item.delete() != null) {
            return describe(
                    "DELETE", item.delete().key(), item.delete().conditionExpression(), item.delete().expressionAttributeValues());
        }
        return describe(
                "CHECK",
                item.conditionCheck().key(),
                item.conditionCheck().conditionExpression(),
                item.conditionCheck().expressionAttributeValues());
    }

    private static String describe(
            String operation, Map<String, AttributeValue> key, String condition, Map<String, AttributeValue> values) {
        Map<String, String> bound = new TreeMap<>();
        values.forEach((name, value) -> bound.put(name, value.s() != null ? value.s() : value.n()));
        return operation + " " + key.get("pk").s() + " IF " + condition + " " + bound;
    }
}
