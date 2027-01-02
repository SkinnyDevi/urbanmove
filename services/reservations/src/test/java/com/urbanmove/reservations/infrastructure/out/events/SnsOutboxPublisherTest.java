package com.urbanmove.reservations.infrastructure.out.events;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.infrastructure.aws.AwsClients;
import com.urbanmove.reservations.infrastructure.logging.JsonLogEncoder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import software.amazon.awssdk.awscore.AwsRequest;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemResponse;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.sns.model.PublishResponse;
import software.amazon.awssdk.services.sns.model.SnsException;

/** Tests unitarios de `SnsOutboxPublisher`: orden publicar-borrar, plazos, correlación y recorrido de pendientes. */
final class SnsOutboxPublisherTest {

    private static final UUID FIRST = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID SECOND = UUID.fromString("22222222-2222-4222-8222-222222222222");

    private final Map<String, Map<String, AttributeValue>> outbox = new LinkedHashMap<>();
    private final List<String> calls = new ArrayList<>();
    private String failingEnvelope = "none";

    private final SnsOutboxPublisher publisher = new SnsOutboxPublisher(dynamo(), sns(), "table", "topic");

    @AfterEach
    void clearCorrelation() {
        MDC.clear();
    }

    @Test
    void dispatchPublishesThenDeletesWithTheCorrelationOfEachEvent() {
        store(FIRST, "corr-1");
        store(SECOND, " ");
        MDC.put(JsonLogEncoder.CORRELATION_ID, "request");

        publisher.dispatch(List.of(event(FIRST), event(SECOND)));

        assertEquals(
                List.of(
                        "get " + FIRST + " [request] -",
                        "publish envelope-" + FIRST + " [corr-1] -",
                        "delete " + FIRST + " [corr-1] -",
                        "get " + SECOND + " [request] -",
                        "publish envelope-" + SECOND + " [request] -",
                        "delete " + SECOND + " [request] -"),
                calls);
        assertEquals("request", MDC.get(JsonLogEncoder.CORRELATION_ID));
    }

    @Test
    void bestEffortLimitsEveryCallAndSkipsEventsAlreadyRelayed() {
        store(FIRST, "corr-1");

        publisher.dispatchBestEffort(List.of(event(SECOND), event(FIRST)));

        String limit = AwsClients.SWEEP_DISPATCH_CALL_TIMEOUT.toString();
        assertEquals(
                List.of(
                        "get " + SECOND + " [null] " + limit,
                        "get " + FIRST + " [null] " + limit,
                        "publish envelope-" + FIRST + " [corr-1] " + limit,
                        "delete " + FIRST + " [corr-1] " + limit),
                calls);
    }

    @Test
    void failedEventStaysInTheOutboxAndDoesNotStopTheNextOne() {
        store(FIRST, "corr-1");
        store(SECOND, "corr-2");
        failingEnvelope = "envelope-" + FIRST;

        publisher.dispatch(List.of(event(FIRST), event(SECOND)));

        assertEquals(List.of("OUTBOX#" + FIRST), List.copyOf(outbox.keySet()));
        assertEquals(null, MDC.get(JsonLogEncoder.CORRELATION_ID));
    }

    @Test
    void relayWalksEveryPageAndCountsOnlyThePublishedOnes() {
        store(FIRST, "corr-1");
        store(SECOND, "corr-2");
        failingEnvelope = "envelope-" + FIRST;

        assertEquals(1, publisher.relayPending());
        assertEquals(2, calls.stream().filter(call -> call.startsWith("query")).count());
        assertEquals(List.of("OUTBOX#" + FIRST), List.copyOf(outbox.keySet()));
    }

    private static EventDispatcher.OutgoingEvent event(UUID eventId) {
        return new EventDispatcher.OutgoingEvent(eventId, UUID.randomUUID(), null);
    }

    private void store(UUID eventId, String correlationId) {
        String pk = "OUTBOX#" + eventId;
        outbox.put(pk, Map.of(
                "pk", AttributeValue.fromS(pk),
                "eventId", AttributeValue.fromS(eventId.toString()),
                "eventType", AttributeValue.fromS("VehicleReserved"),
                "correlationId", AttributeValue.fromS(correlationId),
                "envelope", AttributeValue.fromS("envelope-" + eventId)));
    }

    private void record(String call, AwsRequest request) {
        String limit = request.overrideConfiguration()
                .flatMap(c -> c.apiCallTimeout().filter(t -> c.apiCallAttemptTimeout().equals(Optional.of(t))))
                .map(Duration::toString)
                .orElse("-");
        calls.add(call + " [" + MDC.get(JsonLogEncoder.CORRELATION_ID) + "] " + limit);
    }

    private static String idOf(Map<String, AttributeValue> key) {
        return key.get("pk").s().substring("OUTBOX#".length());
    }

    private DynamoDbClient dynamo() {
        return new DynamoDbClient() {
            @Override
            public GetItemResponse getItem(GetItemRequest request) {
                record("get " + idOf(request.key()), request);
                return GetItemResponse.builder().item(outbox.get(request.key().get("pk").s())).build();
            }

            /** Una página por evento, con cursor mientras queden más. */
            @Override
            public QueryResponse query(QueryRequest request) {
                record("query", request);
                List<Map<String, AttributeValue>> items = List.copyOf(outbox.values());
                if (request.hasExclusiveStartKey()) {
                    return QueryResponse.builder().items(List.of(items.getLast())).build();
                }
                return QueryResponse.builder()
                        .items(List.of(items.getFirst()))
                        .lastEvaluatedKey(Map.of("pk", items.getFirst().get("pk")))
                        .build();
            }

            @Override
            public DeleteItemResponse deleteItem(DeleteItemRequest request) {
                record("delete " + idOf(request.key()), request);
                outbox.remove(request.key().get("pk").s());
                return DeleteItemResponse.builder().build();
            }

            @Override
            public String serviceName() {
                return "dynamodb";
            }

            @Override
            public void close() {
            }
        };
    }

    private SnsClient sns() {
        return new SnsClient() {
            @Override
            public PublishResponse publish(PublishRequest request) {
                record("publish " + request.message(), request);
                if (request.message().equals(failingEnvelope)) {
                    throw SnsException.builder().message("SNS is down").build();
                }
                return PublishResponse.builder().messageId("sns-1").build();
            }

            @Override
            public String serviceName() {
                return "sns";
            }

            @Override
            public void close() {
            }
        };
    }
}
