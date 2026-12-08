package com.urbanmove.reservationexpiration.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.reservationexpiration.architecture.model.expiration.BatchSize;
import com.urbanmove.reservationexpiration.architecture.model.expiration.ExpirationBatch;
import com.urbanmove.reservationexpiration.architecture.model.expiration.ExpirationRunSummary;
import com.urbanmove.reservationexpiration.architecture.ports.in.expiration.RunExpirationSweep;
import com.urbanmove.reservationexpiration.architecture.ports.in.expiration.RunExpirationSweep.Command;
import com.urbanmove.reservationexpiration.architecture.ports.in.expiration.RunExpirationSweep.Result;
import com.urbanmove.reservationexpiration.architecture.ports.in.expiration.RunExpirationSweep.StopReason;
import com.urbanmove.reservationexpiration.architecture.ports.out.reservations.ReservationsExpirationClient;
import com.urbanmove.reservationexpiration.architecture.ports.out.reservations.ReservationsExpirationClient.CallOutcome;
import com.urbanmove.reservationexpiration.architecture.usecases.expiration.RunExpirationSweepUseCase;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;

/** Pruebas unitarias del caso de uso RunExpirationSweepUseCase con un fake en memoria. */
final class RunExpirationSweepUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");
    private static final UUID CORRELATION_ID = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final BatchSize BATCH_50 = new BatchSize(50);

    private static List<String> ids(int count, String prefix) {
        List<String> list = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            list.add("res-" + prefix + "-" + i);
        }
        return list;
    }

    @Test
    void completesInSingleBatchWhenHasMoreIsFalse() {
        InMemoryReservationsClient client = new InMemoryReservationsClient(
                new CallOutcome.Succeeded(new ExpirationBatch(2, List.of("res-1", "res-2"), false, NOW), 1));
        RunExpirationSweepUseCase useCase = new RunExpirationSweepUseCase(client, Duration.ofSeconds(15));

        Result result = useCase.execute(new Command(CORRELATION_ID, BATCH_50, () -> 30_000L));

        Result.Completed completed = assertInstanceOf(Result.Completed.class, result);
        ExpirationRunSummary summary = completed.summary();
        assertEquals(CORRELATION_ID, summary.batchCorrelationId());
        assertEquals(2, summary.totalExpired());
        assertEquals(1, summary.batchesProcessed());
        assertFalse(summary.hasMore());
        assertEquals(1, summary.totalAttempts());
        assertEquals(List.of(new RecordedCall(CORRELATION_ID, BATCH_50)), client.calls());
    }

    @Test
    void completesWithZeroExpiredWhenNothingIsPending() {
        InMemoryReservationsClient client = new InMemoryReservationsClient(
                new CallOutcome.Succeeded(new ExpirationBatch(0, List.of(), false, NOW), 1));
        RunExpirationSweepUseCase useCase = new RunExpirationSweepUseCase(client, Duration.ofSeconds(15));

        Result result = useCase.execute(new Command(CORRELATION_ID, BATCH_50, () -> 30_000L));

        Result.Completed completed = assertInstanceOf(Result.Completed.class, result);
        assertEquals(0, completed.summary().totalExpired());
        assertEquals(1, completed.summary().batchesProcessed());
        assertFalse(completed.summary().hasMore());
        assertEquals(1, completed.summary().totalAttempts());
    }

    @Test
    void loopsThroughMultipleBatchesUntilHasMoreIsFalse() {
        InMemoryReservationsClient client = new InMemoryReservationsClient(
                new CallOutcome.Succeeded(new ExpirationBatch(50, ids(50, "a"), true, NOW), 1),
                new CallOutcome.Succeeded(new ExpirationBatch(50, ids(50, "b"), true, NOW), 2),
                new CallOutcome.Succeeded(new ExpirationBatch(12, ids(12, "c"), false, NOW), 1));
        RunExpirationSweepUseCase useCase = new RunExpirationSweepUseCase(client, Duration.ofSeconds(15));

        Result result = useCase.execute(new Command(CORRELATION_ID, BATCH_50, () -> 30_000L));

        Result.Completed completed = assertInstanceOf(Result.Completed.class, result);
        ExpirationRunSummary summary = completed.summary();
        assertEquals(112, summary.totalExpired());
        assertEquals(3, summary.batchesProcessed());
        assertFalse(summary.hasMore());
        assertEquals(4, summary.totalAttempts());
        assertEquals(3, client.calls().size());
        assertTrue(client.calls().stream().allMatch(c -> c.correlationId().equals(CORRELATION_ID) && c.maxBatchSize().equals(BATCH_50)));
    }

    @Test
    void stopsEarlyBeforeFirstBatchWhenSafetyMarginAlreadyReached() {
        InMemoryReservationsClient client = new InMemoryReservationsClient(
                new CallOutcome.Succeeded(new ExpirationBatch(5, ids(5, "s"), false, NOW), 1));
        RunExpirationSweepUseCase useCase = new RunExpirationSweepUseCase(client, Duration.ofSeconds(15));

        Result result = useCase.execute(new Command(CORRELATION_ID, BATCH_50, () -> 15_000L));

        Result.StoppedEarly stopped = assertInstanceOf(Result.StoppedEarly.class, result);
        assertEquals(StopReason.SAFETY_MARGIN_REACHED, stopped.reason());
        assertEquals(0, stopped.summary().totalExpired());
        assertEquals(0, stopped.summary().batchesProcessed());
        assertEquals(0, stopped.summary().totalAttempts());
        assertTrue(stopped.summary().hasMore());
        assertTrue(client.calls().isEmpty());
    }

    @Test
    void stopsEarlyBetweenBatchesWhenRemainingTimeDropsBelowSafetyMargin() {
        InMemoryReservationsClient client = new InMemoryReservationsClient(
                new CallOutcome.Succeeded(new ExpirationBatch(50, ids(50, "m1"), true, NOW), 1),
                new CallOutcome.Succeeded(new ExpirationBatch(10, ids(10, "m2"), false, NOW), 1));
        RunExpirationSweepUseCase useCase = new RunExpirationSweepUseCase(client, Duration.ofSeconds(15));

        Deque<Long> remaining = new ArrayDeque<>(List.of(25_000L, 14_999L));
        LongSupplier clock = remaining::removeFirst;

        Result result = useCase.execute(new Command(CORRELATION_ID, BATCH_50, clock));

        Result.StoppedEarly stopped = assertInstanceOf(Result.StoppedEarly.class, result);
        assertEquals(StopReason.SAFETY_MARGIN_REACHED, stopped.reason());
        assertEquals(50, stopped.summary().totalExpired());
        assertEquals(1, stopped.summary().batchesProcessed());
        assertEquals(1, stopped.summary().totalAttempts());
        assertTrue(stopped.summary().hasMore());
        assertEquals(1, client.calls().size());
    }

    @Test
    void stopsEarlyWhenZeroProgressIsReportedWithHasMoreTrue() {
        InMemoryReservationsClient client = new InMemoryReservationsClient(
                new CallOutcome.Succeeded(new ExpirationBatch(10, ids(10, "z1"), true, NOW), 1),
                new CallOutcome.Succeeded(new ExpirationBatch(0, List.of(), true, NOW), 1),
                new CallOutcome.Succeeded(new ExpirationBatch(5, ids(5, "z2"), false, NOW), 1));
        RunExpirationSweepUseCase useCase = new RunExpirationSweepUseCase(client, Duration.ofSeconds(15));

        Result result = useCase.execute(new Command(CORRELATION_ID, BATCH_50, () -> 30_000L));

        Result.StoppedEarly stopped = assertInstanceOf(Result.StoppedEarly.class, result);
        assertEquals(StopReason.ZERO_PROGRESS_WITH_HAS_MORE, stopped.reason());
        assertEquals(10, stopped.summary().totalExpired());
        assertEquals(2, stopped.summary().batchesProcessed());
        assertEquals(2, stopped.summary().totalAttempts());
        assertTrue(stopped.summary().hasMore());
        assertEquals(2, client.calls().size());
    }

    @Test
    void propagatesClientFailureWithAccumulatedTotals() {
        IOException cause = new IOException("connection reset");
        InMemoryReservationsClient client = new InMemoryReservationsClient(
                new CallOutcome.Succeeded(new ExpirationBatch(30, ids(30, "f1"), true, NOW), 1),
                new CallOutcome.Failed(3, "reservations unavailable after 3 attempts", cause));
        RunExpirationSweepUseCase useCase = new RunExpirationSweepUseCase(client, Duration.ofSeconds(15));

        Result result = useCase.execute(new Command(CORRELATION_ID, BATCH_50, () -> 30_000L));

        Result.Failed failed = assertInstanceOf(Result.Failed.class, result);
        assertEquals(CORRELATION_ID, failed.batchCorrelationId());
        assertEquals(30, failed.totalExpired());
        assertEquals(1, failed.batchesProcessed());
        assertEquals(4, failed.totalAttempts());
        assertEquals("reservations unavailable after 3 attempts", failed.reason());
        assertSame(cause, failed.cause());
    }

    @Test
    void enforcesModelAndConstructorInvariants() {
        List<String> mutable = new ArrayList<>(List.of("res-1"));
        ExpirationBatch batch = new ExpirationBatch(1, mutable, false, NOW);
        mutable.add("res-2");
        assertEquals(List.of("res-1"), batch.reservationIds());

        assertThrows(IllegalArgumentException.class, () -> new ExpirationBatch(-1, List.of(), false, NOW));
        assertThrows(IllegalArgumentException.class, () -> new ExpirationBatch(2, List.of("res-1"), false, NOW));
        assertThrows(IllegalArgumentException.class, () -> new ExpirationBatch(2, List.of("res-1", "res-1"), false, NOW));
        assertThrows(IllegalArgumentException.class, () -> new ExpirationBatch(1, List.of("invalid-id"), false, NOW));
        assertThrows(IllegalArgumentException.class, () -> new ExpirationRunSummary(CORRELATION_ID, -1, 0, false, 0));
        assertThrows(IllegalArgumentException.class, () -> new ExpirationRunSummary(CORRELATION_ID, 0, -1, false, 0));
        assertThrows(IllegalArgumentException.class, () -> new ExpirationRunSummary(CORRELATION_ID, 0, 0, false, -1));
        assertThrows(IllegalArgumentException.class, () -> new BatchSize(0));
        assertThrows(IllegalArgumentException.class, () -> new BatchSize(201));
        assertThrows(NullPointerException.class, () -> new RunExpirationSweepUseCase(null, Duration.ofSeconds(5)));
        assertThrows(NullPointerException.class, () -> new RunExpirationSweepUseCase(new InMemoryReservationsClient(), null));
        assertThrows(IllegalArgumentException.class,
                () -> new RunExpirationSweepUseCase(new InMemoryReservationsClient(), Duration.ofMillis(-1)));
    }

    private record RecordedCall(UUID correlationId, BatchSize maxBatchSize) {
    }

    private static final class InMemoryReservationsClient implements ReservationsExpirationClient {
        private final Deque<CallOutcome> outcomes;
        private final List<RecordedCall> calls = new ArrayList<>();

        private InMemoryReservationsClient(CallOutcome... outcomes) {
            this.outcomes = new ArrayDeque<>(List.of(outcomes));
        }

        @Override
        public CallOutcome expireBatch(UUID batchCorrelationId, BatchSize maxBatchSize) {
            calls.add(new RecordedCall(batchCorrelationId, maxBatchSize));
            if (outcomes.isEmpty()) {
                throw new AssertionError("Unexpected extra call to expireBatch");
            }
            return outcomes.removeFirst();
        }

        List<RecordedCall> calls() {
            return List.copyOf(calls);
        }
    }
}
