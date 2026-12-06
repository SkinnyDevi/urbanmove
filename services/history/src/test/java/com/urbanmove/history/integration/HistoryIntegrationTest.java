package com.urbanmove.history.integration;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** El servicio history completo contra DynamoDB, SNS y SQS en LocalStack. */
class HistoryIntegrationTest extends HistoryTestSupport {
    private static final String STAFF = token("usr-staff", "maintenance");
    private static final String ADMIN = token("usr-admin", "admin");

    @Test
    void healthReportsDynamoDbAndSqsWithCorrelationId() {
        HttpResponse<String> response = get("/health", null);
        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("X-Correlation-Id").isPresent());

        JsonNode health = json(response);
        assertEquals("UP", health.get("status").asText());
        assertEquals("history-service", health.get("service").asText());
        assertEquals("UP", health.get("checks").get("dynamodb").asText());
        assertEquals("UP", health.get("checks").get("sqs").asText());
    }

    @Nested
    class EventProjection {
        @Test
        void allTwelveSubscribedEventsAreProjectedWithExactEnvelopeAndPayload() {
            String vehicleId = newVehicle();
            String userId = newUser();
            UUID flow = UUID.randomUUID();
            Instant t0 = Instant.parse("2026-11-10T08:00:00.000Z");

            List<String> eventIds = new ArrayList<>();
            List<ObjectNode> events = List.of(
                    example("VehiclePurchased", vehicleId, null, t0.plusSeconds(1), flow),
                    example("VehicleReserved", vehicleId, userId, t0.plusSeconds(2), flow),
                    example("ReservationCancelled", vehicleId, userId, t0.plusSeconds(3), flow),
                    example("ReservationExpired", vehicleId, userId, t0.plusSeconds(4), flow),
                    example("RideStarted", vehicleId, userId, t0.plusSeconds(5), flow),
                    example("RideFinished", vehicleId, userId, t0.plusSeconds(6), flow),
                    example("VehicleBatteryLow", vehicleId, null, t0.plusSeconds(7), flow),
                    example("VehicleWithdrawnForMaintenance", vehicleId, null, t0.plusSeconds(8), flow),
                    example("VehicleReturnedToService", vehicleId, null, t0.plusSeconds(9), flow),
                    example("RelocationOrderCreated", null, null, t0.plusSeconds(10), flow),
                    relocationCompleted(List.of(vehicleId), "triana", t0.plusSeconds(11)),
                    example("VehicleRetired", vehicleId, null, t0.plusSeconds(12), flow));

            // Asegura correlationId común en el relocationCompleted también
            events.get(10).put("correlationId", flow.toString());

            for (ObjectNode event : events) {
                eventIds.add(event.get("eventId").asText());
                publish(event);
            }

            awaitEventInGlobalHistory(eventIds.get(11));
            JsonNode byFlow = json(get("/history/events?correlationId=" + flow + "&limit=50", STAFF));
            assertEquals(12, byFlow.get("items").size());

            // Orden cronológico inverso
            assertEquals("VehicleRetired", byFlow.get("items").get(0).get("eventType").asText());
            assertEquals("VehiclePurchased", byFlow.get("items").get(11).get("eventType").asText());

            // VehicleRetired serializa zoneId como null y tiene recordedAt válido
            JsonNode retiredItem = byFlow.get("items").get(0);
            assertTrue(retiredItem.get("zoneId").isNull());
            assertTrue(retiredItem.hasNonNull("recordedAt"));
            assertTrue(retiredItem.get("payload").isObject());

            // Vehicle timeline incluye todos los eventos del vehículo + RelocationOrderCompleted (11 eventos; RelocationOrderCreated no tiene vehicleId)
            JsonNode vehicleTimeline = awaitVehicleEvents(vehicleId, 11);
            assertEquals(11, vehicleTimeline.get("items").size());
            assertEquals(vehicleId, vehicleTimeline.get("vehicleId").asText());

            // User timeline incluye los 5 eventos de usuario
            JsonNode userTimeline = awaitUserEvents(userId, 5);
            assertEquals(5, userTimeline.get("items").size());
            assertEquals(userId, userTimeline.get("userId").asText());
        }

        @Test
        void vehicleRetiredIsExcludedFromZoneFilteredQueries() {
            String vehicleId = newVehicle();
            UUID flow = UUID.randomUUID();
            ObjectNode retired = example("VehicleRetired", vehicleId, null, Instant.parse("2026-11-11T10:00:00.000Z"), flow);
            publish(retired);
            awaitVehicleEvents(vehicleId, 1);

            JsonNode byZone = json(get("/history/events?zoneId=tafira&correlationId=" + flow, STAFF));
            assertTrue(byZone.get("items").isEmpty());
        }

        @Test
        void relocationOrderCompletedWithMultipleVehiclesAppearsOnceGloballyAndInEachVehicleTimeline() {
            String v1 = newVehicle();
            String v2 = newVehicle();
            ObjectNode relocation = relocationCompleted(List.of(v1, v2), "vegueta", Instant.parse("2026-11-12T12:00:00.000Z"));
            String eventId = relocation.get("eventId").asText();

            publish(relocation);

            JsonNode globalItem = awaitEventInGlobalHistory(eventId);
            assertTrue(globalItem.get("vehicleId").isNull());
            assertEquals("vegueta", globalItem.get("zoneId").asText());

            JsonNode t1 = awaitVehicleEvents(v1, 1);
            JsonNode t2 = awaitVehicleEvents(v2, 1);
            assertEquals(eventId, t1.get("items").get(0).get("eventId").asText());
            assertTrue(t1.get("items").get(0).get("vehicleId").isNull());
            assertEquals(eventId, t2.get("items").get(0).get("eventId").asText());
            assertTrue(t2.get("items").get(0).get("vehicleId").isNull());
        }
    }

    @Nested
    class IdempotentConsumerAndDlq {
        @Test
        void duplicateEventIdIsIgnoredAcrossGlobalVehicleAndUserTimelines() {
            String vehicleId = newVehicle();
            String userId = newUser();
            ObjectNode reserved = example("VehicleReserved", vehicleId, userId, Instant.parse("2026-11-13T09:00:00.000Z"), null);

            publish(reserved);
            awaitVehicleEvents(vehicleId, 1);

            publish(reserved);
            pause(2000);

            JsonNode vehicleTimeline = json(get("/history/vehicles/" + vehicleId, STAFF));
            JsonNode userTimeline = json(get("/history/users/" + userId, token(userId, "user")));
            JsonNode globalByCorr = json(get("/history/events?correlationId=" + reserved.get("correlationId").asText(), STAFF));

            assertEquals(1, vehicleTimeline.get("items").size());
            assertEquals(1, userTimeline.get("items").size());
            assertEquals(1, globalByCorr.get("items").size());
        }

        @Test
        void malformedMessageEndsInHistoryDlqAfterRetries() {
            String marker = "malformed-history-" + UUID.randomUUID();
            publishRaw("{\"eventType\":\"VehicleReserved\",\"note\":\"" + marker + "\"}", "VehicleReserved");

            assertTrue(awaitInDlq(marker));
        }

        @Test
        void unsubscribedEventSentToQueueIsIgnoredWithoutGoingToDlq() {
            ObjectNode userRegistered = example("UserRegistered", null, newUser(), Instant.now(), null);
            String eventId = userRegistered.get("eventId").asText();

            sendDirectlyToQueue(userRegistered.toString());
            pause(2500);

            assertFalse(awaitInDlqQuickly(eventId));
            JsonNode global = json(get("/history/events?correlationId=" + userRegistered.get("correlationId").asText(), STAFF));
            assertTrue(global.get("items").isEmpty());
        }
    }

    @Nested
    class QueriesFiltersAndPagination {
        @Test
        void reverseChronologicalCursorPaginationVisitsEveryEventOnce() {
            UUID flow = UUID.randomUUID();
            String vehicleId = newVehicle();
            Instant base = Instant.parse("2026-11-14T10:00:00.000Z");

            List<String> expectedOrder = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                ObjectNode event = example("VehicleBatteryLow", vehicleId, null, base.plusMillis(i * 100L), flow);
                expectedOrder.add(0, event.get("eventId").asText());
                publish(event);
            }
            awaitVehicleEvents(vehicleId, 5);

            List<String> actualOrder = new ArrayList<>();
            String cursor = null;
            int pages = 0;
            do {
                String path = "/history/events?correlationId=" + flow + "&limit=2"
                        + (cursor == null ? "" : "&cursor=" + cursor);
                JsonNode page = json(get(path, STAFF));
                page.get("items").forEach(item -> actualOrder.add(item.get("eventId").asText()));
                cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
                pages++;
            } while (cursor != null && pages < 10);

            assertEquals(expectedOrder, actualOrder);
        }

        @Test
        void distinguishesUnknownEntity404FromFilteredEmpty200() {
            assertEquals(404, get("/history/vehicles/veh-unknown-999", STAFF).statusCode());
            assertEquals(404, get("/history/users/usr-unknown-999", ADMIN).statusCode());

            String vehicleId = newVehicle();
            String userId = newUser();
            publish(example("VehicleReserved", vehicleId, userId, Instant.parse("2026-11-14T12:00:00.000Z"), null));
            awaitVehicleEvents(vehicleId, 1);

            HttpResponse<String> vehicleFiltered = get(
                    "/history/vehicles/" + vehicleId + "?eventType=VehicleRetired", STAFF);
            assertEquals(200, vehicleFiltered.statusCode());
            assertTrue(json(vehicleFiltered).get("items").isEmpty());

            HttpResponse<String> userFiltered = get(
                    "/history/users/" + userId + "?from=2026-12-01T00:00:00Z&to=2026-12-02T00:00:00Z",
                    token(userId, "user"));
            assertEquals(200, userFiltered.statusCode());
            assertTrue(json(userFiltered).get("items").isEmpty());
        }

        @Test
        void combinedZoneEventTypeAndInclusiveTimeWindowFiltersWork() {
            String vehicleId = newVehicle();
            String userId = newUser();
            Instant t1 = Instant.parse("2026-11-14T14:00:00.000Z");
            Instant t2 = Instant.parse("2026-11-14T14:05:00.000Z");

            ObjectNode reserved = example("VehicleReserved", vehicleId, userId, t1, null);
            ((ObjectNode) reserved.get("payload")).put("zoneId", "santa-catalina");
            ObjectNode finished = example("RideFinished", vehicleId, userId, t2, null);
            ((ObjectNode) finished.get("payload")).put("destinationZoneId", "las-canteras");

            publish(reserved);
            publish(finished);
            awaitVehicleEvents(vehicleId, 2);

            JsonNode match = json(get("/history/events?zoneId=santa-catalina&eventType=VehicleReserved"
                    + "&userId=" + userId + "&vehicleId=" + vehicleId + "&from=" + t1 + "&to=" + t1, STAFF));
            assertEquals(1, match.get("items").size());
            assertEquals(reserved.get("eventId").asText(), match.get("items").get(0).get("eventId").asText());
        }
    }

    @Nested
    class SecurityAndCorrelationId {
        @Test
        void enforcesRoleBasedAccessControlAndUserSelfRestriction() {
            String targetUser = newUser();
            String otherUser = newUser();
            String vehicleId = newVehicle();
            publish(example("VehicleReserved", vehicleId, targetUser, Instant.now(), null));
            awaitUserEvents(targetUser, 1);

            assertEquals(401, get("/history/events", null).statusCode());
            assertEquals(403, get("/history/events", token(targetUser, "user")).statusCode());
            assertEquals(200, get("/history/events", STAFF).statusCode());
            assertEquals(200, get("/history/events", ADMIN).statusCode());

            assertEquals(403, get("/history/vehicles/" + vehicleId, token(targetUser, "user")).statusCode());
            assertEquals(200, get("/history/vehicles/" + vehicleId, STAFF).statusCode());
            assertEquals(200, get("/history/vehicles/" + vehicleId, ADMIN).statusCode());

            assertEquals(200, get("/history/users/" + targetUser, token(targetUser, "user")).statusCode());
            assertEquals(403, get("/history/users/" + targetUser, token(otherUser, "user")).statusCode());
            assertEquals(403, get("/history/users/" + targetUser, STAFF).statusCode());
            assertEquals(200, get("/history/users/" + targetUser, ADMIN).statusCode());
        }

        @Test
        void propagatesCustomCorrelationIdOnSuccessAndProblemDetailsErrors() {
            String corrId = UUID.randomUUID().toString();

            HttpResponse<String> ok = getWithCorrelation("/history/events?limit=1", STAFF, corrId);
            assertEquals(200, ok.statusCode());
            assertEquals(corrId, ok.headers().firstValue("X-Correlation-Id").orElse(null));

            HttpResponse<String> notFound = getWithCorrelation("/history/vehicles/veh-missing-404", STAFF, corrId);
            assertEquals(404, notFound.statusCode());
            assertEquals(corrId, notFound.headers().firstValue("X-Correlation-Id").orElse(null));
            assertEquals(corrId, json(notFound).get("correlationId").asText());
        }
    }

    @Test
    void longPollingOnAnEmptyQueueDoesNotTimeOut() {
        String emptyQueue = SQS.createQueue(r -> r.queueName("empty-" + UUID.randomUUID())).queueUrl();
        int waitSeconds = 5;
        var config = new com.urbanmove.history.infrastructure.ServiceConfig("test", 0, "us-east-1",
                "http://" + LOCALSTACK.getHost() + ":" + LOCALSTACK.getMappedPort(4566), "unused", false,
                emptyQueue, waitSeconds, TEST_JWT_SECRET);
        try (var http = com.urbanmove.history.infrastructure.aws.AwsClients.longPollingHttpClient(waitSeconds);
             var sqs = com.urbanmove.history.infrastructure.aws.AwsClients.sqs(config, http)) {
            long start = System.nanoTime();

            var messages = assertDoesNotThrow(() -> sqs.receiveMessage(r -> r.queueUrl(emptyQueue)
                    .waitTimeSeconds(waitSeconds)
                    .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(waitSeconds + 5L))
                            .apiCallAttemptTimeout(Duration.ofSeconds(waitSeconds + 5L)))).messages());

            assertTrue(messages.isEmpty());
            assertTrue(System.nanoTime() - start >= Duration.ofSeconds(waitSeconds - 1).toNanos(),
                    "SQS ha esperado de verdad antes de contestar");
        }
    }
}
