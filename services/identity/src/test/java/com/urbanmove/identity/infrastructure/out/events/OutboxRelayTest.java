package com.urbanmove.identity.infrastructure.out.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.urbanmove.identity.infrastructure.logging.JsonLogEncoder;
import com.urbanmove.identity.infrastructure.out.persistence.IdentityTable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemResponse;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.sns.model.PublishResponse;
import software.amazon.awssdk.services.sns.model.SnsException;

final class OutboxRelayTest {

    private static final UUID FIRST = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID SECOND = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID FIRST_CORRELATION = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final UUID SECOND_CORRELATION = UUID.fromString("00000000-0000-4000-8000-0000000000a2");

    private final Logger publisherLog = (Logger) LoggerFactory.getLogger(SnsOutboxPublisher.class);
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();
    private final TwoPageOutbox dynamo = new TwoPageOutbox();
    private final FlakyBus sns = new FlakyBus();
    private final OutboxStore store = new OutboxStore(dynamo, IdentityTable.TABLE_NAME);
    private final OutboxRelay relay =
            new OutboxRelay(store, new SnsOutboxPublisher(store, sns, "arn:aws:sns:us-east-1:000000000000:events"));

    @BeforeEach
    void captureLogs() {
        logged.start();
        publisherLog.addAppender(logged);
    }

    @AfterEach
    void releaseLogs() {
        publisherLog.detachAppender(logged);
    }

    @Test
    void publishesEveryPageAndRemovesWhatWasPublished() {
        assertEquals(2, relay.relayPending());

        assertEquals(List.of("envelope-" + FIRST, "envelope-" + SECOND), sns.published);
        assertEquals(List.of("OUTBOX#" + FIRST, "OUTBOX#" + SECOND), dynamo.removed);
    }

    @Test
    void anEventThatFailsStaysPendingAndDoesNotStopTheRest() {
        sns.failing.add("envelope-" + FIRST);

        assertEquals(1, relay.relayPending());

        assertEquals(List.of("OUTBOX#" + SECOND), dynamo.removed);
    }

    @Test
    void successAndFailureAreLoggedWithTheCorrelationOfTheEvent() {
        sns.failing.add("envelope-" + FIRST);

        relay.relayPending();

        assertEquals(List.of(Level.WARN, Level.INFO), logged.list.stream().map(ILoggingEvent::getLevel).toList());
        assertEquals(
                List.of(FIRST_CORRELATION.toString(), SECOND_CORRELATION.toString()),
                logged.list.stream()
                        .map(event -> event.getMDCPropertyMap().get(JsonLogEncoder.CORRELATION_ID))
                        .toList());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "not-a-uuid"})
    void anEventWithoutAValidCorrelationIsPublishedAndDoesNotStopTheRest(String correlationId) {
        dynamo.firstCorrelation = correlationId;

        assertEquals(2, relay.relayPending());

        assertEquals(List.of("envelope-" + FIRST, "envelope-" + SECOND), sns.published);
        assertEquals(List.of("OUTBOX#" + FIRST, "OUTBOX#" + SECOND), dynamo.removed);
        assertNull(logged.list.getFirst().getMDCPropertyMap().get(JsonLogEncoder.CORRELATION_ID));
    }

    @Test
    void anEventWhoseIdIsNotAUuidIsPublishedAndRemovedByItsKey() {
        dynamo.firstEventId = "legacy-event";

        assertEquals(2, relay.relayPending());

        assertEquals(List.of("envelope-" + FIRST, "envelope-" + SECOND), sns.published);
        assertEquals(List.of("OUTBOX#" + FIRST, "OUTBOX#" + SECOND), dynamo.removed);
    }

    /** Outbox con dos eventos, uno por página. */
    private static final class TwoPageOutbox implements DynamoDbClient {

        private final List<String> removed = new ArrayList<>();
        private String firstEventId = FIRST.toString();
        private String firstCorrelation = FIRST_CORRELATION.toString();

        @Override
        public QueryResponse query(QueryRequest request) {
            if (request.exclusiveStartKey().isEmpty()) {
                return QueryResponse.builder()
                        .items(List.of(item(FIRST, firstEventId, firstCorrelation)))
                        .lastEvaluatedKey(Map.of(IdentityTable.PK, AttributeValue.fromS("OUTBOX#" + FIRST)))
                        .build();
            }
            return QueryResponse.builder().items(List.of(item(SECOND, SECOND.toString(), SECOND_CORRELATION.toString()))).build();
        }

        @Override
        public DeleteItemResponse deleteItem(DeleteItemRequest request) {
            removed.add(request.key().get(IdentityTable.PK).s());
            return DeleteItemResponse.builder().build();
        }

        @Override
        public String serviceName() {
            return "dynamodb";
        }

        @Override
        public void close() {
        }

        private static Map<String, AttributeValue> item(UUID key, String eventId, String correlationId) {
            Map<String, AttributeValue> item = new HashMap<>(Map.of(
                    IdentityTable.PK, AttributeValue.fromS("OUTBOX#" + key),
                    "eventId", AttributeValue.fromS(eventId),
                    "eventType", AttributeValue.fromS("UserRegistered"),
                    "envelope", AttributeValue.fromS("envelope-" + key)));
            if (correlationId != null) {
                item.put("correlationId", AttributeValue.fromS(correlationId));
            }
            return item;
        }
    }

    /** Tópico que rechaza los mensajes indicados. */
    private static final class FlakyBus implements SnsClient {

        private final Set<String> failing = new HashSet<>();
        private final List<String> published = new ArrayList<>();

        @Override
        public PublishResponse publish(PublishRequest request) {
            if (failing.contains(request.message())) {
                throw SnsException.builder().message("SNS unavailable").build();
            }
            published.add(request.message());
            return PublishResponse.builder().messageId("msg-" + published.size()).build();
        }

        @Override
        public String serviceName() {
            return "sns";
        }

        @Override
        public void close() {
        }
    }
}
