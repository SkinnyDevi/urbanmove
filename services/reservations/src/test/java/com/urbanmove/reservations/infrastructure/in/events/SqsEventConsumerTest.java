package com.urbanmove.reservations.infrastructure.in.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideFinished;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.infrastructure.logging.JsonLogEncoder;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageResponse;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;

/** Tests unitarios de `SqsEventConsumer`: qué mensajes se borran y cuáles se dejan para reintento o DLQ. */
final class SqsEventConsumerTest {

    private static final String CORRELATION = "22222222-2222-4222-8222-222222222222";
    private static final String RIDE_FINISHED = """
            {
              "eventId": "11111111-1111-4111-8111-111111111111",
              "timestamp": "2026-11-15T09:20:00.000Z",
              "source": "urbanmove.rides",
              "eventType": "RideFinished",
              "schemaVersion": "1.0.0",
              "correlationId": "22222222-2222-4222-8222-222222222222",
              "payload": {
                "rideId": "ride-0456",
                "vehicleId": "veh-0042",
                "vehicleType": "SCOOTER",
                "userId": "usr-0007",
                "originZoneId": "tafira",
                "destinationZoneId": "triana",
                "startedAt": "2026-11-15T09:05:00.000Z",
                "finishedAt": "2026-11-15T09:20:00.000Z"
              }
            }
            """;

    private final List<String> deleted = new ArrayList<>();

    @Test
    void deletesTheMessageForEveryHandledOutcomeWithItsCorrelation() {
        for (ApplyRideFinished.Result result : List.of(
                new ApplyRideFinished.Result.MarkerReleasedOrAbsent(),
                new ApplyRideFinished.Result.MarkerOwnedByOtherRide(),
                new ApplyRideFinished.Result.Duplicate())) {
            deleted.clear();
            consumer(RIDE_FINISHED, _ -> result, false).pollOnce();
            assertEquals(List.of("receipt-1 " + CORRELATION), deleted);
            assertNull(MDC.get(JsonLogEncoder.CORRELATION_ID));
        }
    }

    @Test
    void deletesEventsItDoesNotConsume() {
        consumer(RIDE_FINISHED.replace("\"RideFinished\"", "\"VehicleReserved\""), _ -> unexpected(), false).pollOnce();
        assertEquals(1, deleted.size());
    }

    @Test
    void keepsTheMessageWhenItIsMalformedOrItsUseCaseFails() {
        consumer("{broken", _ -> unexpected(), false).pollOnce();
        consumer(
                        RIDE_FINISHED,
                        _ -> {
                            throw new IllegalStateException("DynamoDB is down");
                        },
                        false)
                .pollOnce();
        assertEquals(List.of(), deleted);
        assertNull(MDC.get(JsonLogEncoder.CORRELATION_ID));
    }

    @Test
    void failingToDeleteDoesNotStopTheBatch() {
        int read = consumer(RIDE_FINISHED, _ -> new ApplyRideFinished.Result.Duplicate(), true).pollOnce();
        assertEquals(1, read);
        assertEquals(1, deleted.size());
        assertNull(MDC.get(JsonLogEncoder.CORRELATION_ID));
    }

    private static ApplyRideFinished.Result unexpected() {
        throw new AssertionError("The use case must not run");
    }

    private SqsEventConsumer consumer(String body, ApplyRideFinished rideFinished, boolean deleteFails) {
        ApplyRideStarted rideStarted = _ -> {
            throw new AssertionError("The use case must not run");
        };
        return new SqsEventConsumer(
                sqsWith(body, deleteFails),
                "http://localhost/reservations-queue",
                0,
                new EventTranslator(new ObjectMapper()),
                new RideEventDispatcher(rideStarted, rideFinished));
    }

    private SqsClient sqsWith(String body, boolean deleteFails) {
        return new SqsClient() {
            @Override
            public ReceiveMessageResponse receiveMessage(ReceiveMessageRequest request) {
                Message message = Message.builder().messageId("m-1").receiptHandle("receipt-1").body(body).build();
                return ReceiveMessageResponse.builder().messages(message).build();
            }

            @Override
            public DeleteMessageResponse deleteMessage(DeleteMessageRequest request) {
                deleted.add(request.receiptHandle() + " " + MDC.get(JsonLogEncoder.CORRELATION_ID));
                if (deleteFails) {
                    throw new IllegalStateException("SQS is down");
                }
                return DeleteMessageResponse.builder().build();
            }

            @Override
            public String serviceName() {
                return "sqs";
            }

            @Override
            public void close() {
            }
        };
    }
}
