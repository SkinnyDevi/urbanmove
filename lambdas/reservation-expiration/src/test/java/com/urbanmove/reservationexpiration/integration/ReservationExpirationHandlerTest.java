package com.urbanmove.reservationexpiration.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazonaws.services.lambda.runtime.ClientContext;
import com.amazonaws.services.lambda.runtime.CognitoIdentity;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.LambdaLogger;
import com.amazonaws.services.lambda.runtime.events.ScheduledEvent;
import com.urbanmove.reservationexpiration.architecture.model.expiration.BatchSize;
import com.urbanmove.reservationexpiration.infrastructure.config.LambdaComponents;
import com.urbanmove.reservationexpiration.infrastructure.config.LambdaConfig;
import com.urbanmove.reservationexpiration.infrastructure.config.ReservationExpirationHandler;
import com.urbanmove.reservationexpiration.infrastructure.config.ReservationExpirationHandlerTestSupport;
import com.urbanmove.reservationexpiration.infrastructure.in.lambda.ExpirationSweepFailedException;
import com.urbanmove.reservationexpiration.infrastructure.logging.JsonLogEncoder;
import com.urbanmove.reservationexpiration.integration.FakeReservations.Reply;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** Pruebas de integración del handler completo (ReservationExpirationHandler + LambdaComponents + FakeReservations). */
final class ReservationExpirationHandlerTest {

    private static final String SECRET = "test-only-secret-with-at-least-32-bytes!!";

    private final FakeReservations reservations = new FakeReservations();

    @AfterEach
    void tearDown() {
        reservations.close();
        MDC.clear();
    }

    private ReservationExpirationHandler handler(int maxAttempts, int maxBatchSize, Duration safetyMargin) {
        LambdaConfig config = new LambdaConfig(
                reservations.url(),
                SECRET,
                Duration.ofMillis(500),
                maxAttempts,
                new BatchSize(maxBatchSize),
                safetyMargin);
        return ReservationExpirationHandlerTestSupport.createHandler(LambdaComponents.create(config));
    }

    @Test
    void processesMultipleBatchesUntilHasMoreIsFalse() {
        reservations.then(
                Reply.of(200,
                        "{\"expiredCount\":2,\"reservationIds\":[\"res-0001\",\"res-0002\"],"
                                + "\"hasMore\":true,\"processedAt\":\"2026-12-07T12:00:00.000Z\"}"),
                Reply.of(200,
                        "{\"expiredCount\":1,\"reservationIds\":[\"res-0003\"],"
                                + "\"hasMore\":false,\"processedAt\":\"2026-12-07T12:00:01.000Z\"}"));
        ReservationExpirationHandler handler = handler(3, 2, Duration.ofSeconds(15));

        Map<String, Object> response = handler.handleRequest(new ScheduledEvent(), FakeContext.constant(30_000));

        assertEquals("COMPLETED", response.get("status"));
        assertEquals(3, response.get("expiredCount"));
        assertEquals(2, response.get("batchesProcessed"));
        assertEquals(false, response.get("hasMore"));
        assertEquals(2, response.get("attempts"));
        String correlationId = (String) response.get("batchCorrelationId");
        assertNotNull(UUID.fromString(correlationId));

        assertEquals(2, reservations.received().size());
        assertTrue(reservations.received().stream()
                .allMatch(req -> correlationId.equals(req.header("X-Correlation-Id"))));
        assertNull(MDC.get(JsonLogEncoder.CORRELATION_ID));
    }

    @Test
    void stopsEarlyWithSuccessWhenRemainingTimeDropsBelowSafetyMarginBeforeSecondBatch() {
        reservations.then(
                Reply.of(200,
                        "{\"expiredCount\":2,\"reservationIds\":[\"res-0001\",\"res-0002\"],"
                                + "\"hasMore\":true,\"processedAt\":\"2026-12-07T12:00:00.000Z\"}"),
                Reply.of(200,
                        "{\"expiredCount\":1,\"reservationIds\":[\"res-0003\"],"
                                + "\"hasMore\":false,\"processedAt\":\"2026-12-07T12:00:01.000Z\"}"));
        ReservationExpirationHandler handler = handler(3, 2, Duration.ofSeconds(15));
        Context shrinkingContext = FakeContext.sequence(25_000, 10_000);

        Map<String, Object> response = handler.handleRequest(new ScheduledEvent(), shrinkingContext);

        assertEquals("STOPPED_EARLY", response.get("status"));
        assertEquals("SAFETY_MARGIN_REACHED", response.get("stopReason"));
        assertEquals(2, response.get("expiredCount"));
        assertEquals(1, response.get("batchesProcessed"));
        assertEquals(true, response.get("hasMore"));
        assertEquals(1, response.get("attempts"));
        assertEquals(1, reservations.received().size(), "no debe iniciar el segundo lote sin margen");
        assertNull(MDC.get(JsonLogEncoder.CORRELATION_ID));
    }

    @Test
    void stopsEarlyWithSuccessWhenServiceReportsZeroProgressWithHasMoreTrue() {
        reservations.always(Reply.of(200,
                "{\"expiredCount\":0,\"reservationIds\":[],\"hasMore\":true,"
                        + "\"processedAt\":\"2026-12-07T12:00:00.000Z\"}"));
        ReservationExpirationHandler handler = handler(3, 50, Duration.ofSeconds(15));

        Map<String, Object> response = handler.handleRequest(new ScheduledEvent(), FakeContext.constant(30_000));

        assertEquals("STOPPED_EARLY", response.get("status"));
        assertEquals("ZERO_PROGRESS_WITH_HAS_MORE", response.get("stopReason"));
        assertEquals(0, response.get("expiredCount"));
        assertEquals(1, response.get("batchesProcessed"));
        assertEquals(true, response.get("hasMore"));
        assertEquals(1, reservations.received().size(), "guarda M4 impide bucle infinito");
    }

    @Test
    void throwsExceptionOnPersistent500SoAwsLambdaRetriesAndRoutesToDlq() {
        reservations.always(Reply.of(500, "{\"type\":\"/problems/internal\"}"));
        ReservationExpirationHandler handler = handler(2, 50, Duration.ofSeconds(15));

        ExpirationSweepFailedException thrown = assertThrows(
                ExpirationSweepFailedException.class,
                () -> handler.handleRequest(new ScheduledEvent(), FakeContext.constant(30_000)));

        assertEquals(0, thrown.totalExpired());
        assertEquals(0, thrown.batchesProcessed());
        assertEquals(2, thrown.totalAttempts());
        assertTrue(thrown.getMessage().contains("500"));
        assertFalse(thrown.getMessage().contains(SECRET));
        assertEquals(2, reservations.received().size());
        assertNull(MDC.get(JsonLogEncoder.CORRELATION_ID));
    }

    @Test
    void throwsExceptionImmediatelyOn401WithoutRetrying() {
        reservations.always(Reply.of(401, "{\"type\":\"/problems/unauthorized\"}"));
        ReservationExpirationHandler handler = handler(3, 50, Duration.ofSeconds(15));

        ExpirationSweepFailedException thrown = assertThrows(
                ExpirationSweepFailedException.class,
                () -> handler.handleRequest(new ScheduledEvent(), FakeContext.constant(30_000)));

        assertEquals(1, thrown.totalAttempts());
        assertTrue(thrown.getMessage().contains("401"));
        assertEquals(1, reservations.received().size());
        assertNull(MDC.get(JsonLogEncoder.CORRELATION_ID));
    }

    @Test
    void toleratesNullContextAndNullEvent() {
        reservations.always(Reply.of(200, FakeReservations.EMPTY_BATCH));
        ReservationExpirationHandler handler = handler(1, 50, Duration.ofSeconds(15));

        Map<String, Object> response = handler.handleRequest(null, null);

        assertEquals("COMPLETED", response.get("status"));
        assertEquals(0, response.get("expiredCount"));
        assertEquals(false, response.get("hasMore"));
    }

    private static final class FakeContext implements Context {
        private final IntSupplier remainingMillis;

        private FakeContext(IntSupplier remainingMillis) {
            this.remainingMillis = remainingMillis;
        }

        static FakeContext constant(int millis) {
            return new FakeContext(() -> millis);
        }

        static FakeContext sequence(Integer... millis) {
            Deque<Integer> queue = new ArrayDeque<>(List.of(millis));
            return new FakeContext(() -> queue.size() > 1 ? queue.removeFirst() : queue.peekFirst());
        }

        @Override
        public String getAwsRequestId() {
            return "req-test-1";
        }

        @Override
        public String getLogGroupName() {
            return "/aws/lambda/reservation-expiration";
        }

        @Override
        public String getLogStreamName() {
            return "test-stream";
        }

        @Override
        public String getFunctionName() {
            return "reservation-expiration";
        }

        @Override
        public String getFunctionVersion() {
            return "$LATEST";
        }

        @Override
        public String getInvokedFunctionArn() {
            return "arn:aws:lambda:us-east-1:000000000000:function:reservation-expiration";
        }

        @Override
        public CognitoIdentity getIdentity() {
            return null;
        }

        @Override
        public ClientContext getClientContext() {
            return null;
        }

        @Override
        public int getRemainingTimeInMillis() {
            return remainingMillis.getAsInt();
        }

        @Override
        public int getMemoryLimitInMB() {
            return 256;
        }

        @Override
        public LambdaLogger getLogger() {
            return null;
        }
    }
}
