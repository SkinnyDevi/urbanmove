package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.IncidentSamples.POLICY;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayPendingIncidents;
import com.urbanmove.incidents.architecture.ports.in.relay.UnexpectedRelayException;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue;
import com.urbanmove.incidents.architecture.usecases.relay.RelayPendingIncidentsUseCase;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Cada resultado se entrega en cuanto se guarda: un `FAILED` no vuelve a salir en otro barrido. */
class RelayOutcomeDeliveryTest extends RelayTestSupport {

    private static final IncidentId FIRST = new IncidentId("inc-1");
    private static final IncidentId SECOND = new IncidentId("inc-2");
    private static final RelayError REFUSAL = new RelayError("maintenance refused the request: invalid token");
    private static final RelayOutcome FIRST_FAILED = new RelayOutcome.Failed(FIRST, CORRELATION_ID, 1, REFUSAL);

    private final List<RelayOutcome> received = new ArrayList<>();

    @BeforeEach
    void storeTwoDueRelaysAndRefuseTheFirst() {
        store.put(open(FIRST, new Queued(T0.minusSeconds(1))));
        store.put(open(SECOND, new Queued(T0)));
        maintenance.replyWith(new MaintenanceFailure.Refused("invalid token"));
    }

    @ParameterizedTest
    @MethodSource("unexpectedFailures")
    void aStoredFailureIsReceivedEvenIfTheNextRelayCrashes(Runnable crash, Class<? extends Throwable> cause) {
        duringTheSecondCall(crash);
        var failure = assertThrows(UnexpectedRelayException.class, () -> sweepInto(received, 10));
        assertEquals(SECOND, failure.incidentId());
        assertEquals(CORRELATION_ID, failure.correlationId());
        assertInstanceOf(cause, failure.getCause());
        assertEquals(List.of(FIRST_FAILED), received);
        assertEquals(List.of(), sweep());
    }

    private static Stream<Arguments> unexpectedFailures() {
        Runnable exception = () -> {
            throw new IllegalStateException("unexpected");
        };
        Runnable error = () -> {
            throw new StackOverflowError();
        };
        return Stream.of(
                arguments(exception, IllegalStateException.class), arguments(error, StackOverflowError.class));
    }

    @Test
    void whatTheReceiverThrowsIsNotAFailureOfTheRelay() {
        RuntimeException thrown = new IllegalStateException("receiver");
        assertSame(thrown, assertThrows(RuntimeException.class, () -> sweepWith(outcome -> {
            throw thrown;
        })));
    }

    @Test
    void aFailureReadingTheQueueBelongsToNoRelay() {
        RuntimeException thrown = new IllegalStateException("queue");
        RelayPendingIncidents relays =
                new RelayPendingIncidentsUseCase(new BrokenQueue(thrown), store, maintenance, POLICY, clock);
        assertSame(thrown, assertThrows(RuntimeException.class, () -> relays.execute(10, received::add)));
    }

    @Test
    void eachOutcomeIsReceivedBeforeTheNextRelayIsSent() {
        List<RelayOutcome> receivedBeforeTheSecondCall = new ArrayList<>();
        duringTheSecondCall(() -> receivedBeforeTheSecondCall.addAll(received));
        sweepInto(received, 10);
        assertEquals(List.of(FIRST_FAILED), receivedBeforeTheSecondCall);
        assertEquals(2, received.size());
    }

    private void duringTheSecondCall(Runnable action) {
        maintenance.beforeReplying(() -> maintenance.beforeReplying(action));
    }

    /** Cola que falla al leerla. */
    private record BrokenQueue(RuntimeException failure) implements RelayQueue {

        @Override
        public List<Incident> findDue(Instant now, int limit) {
            throw failure;
        }

        @Override
        public SaveResult save(Incident incident, long expectedVersion) {
            throw new AssertionError("Nothing should be saved");
        }
    }
}
