package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ERROR;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.POLICY;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.model.relay.Pending.Sending;
import com.urbanmove.incidents.architecture.model.relay.Pending.Waiting;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayPendingIncidents;
import com.urbanmove.incidents.architecture.ports.in.relay.UnexpectedRelayException;
import com.urbanmove.incidents.architecture.ports.out.maintenance.ActiveOrderReply;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import com.urbanmove.incidents.architecture.ports.out.maintenance.OpenOrderReply;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue;
import com.urbanmove.incidents.architecture.usecases.relay.RelayPendingIncidentsUseCase;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Barrido de relés vencidos: qué significa cada respuesta de `maintenance` y cómo se entrega cada resultado. */
class RelayPendingIncidentsUseCaseTest extends RelayTestSupport {

    /** Envío de relés vencidos y significado de cada respuesta de `maintenance`. */
    @Nested
    class Replies {

        private static final MaintenanceOrderId FIRST_ORDER = new MaintenanceOrderId("mnt-1");
        private static final Duration FIRST_WAIT = Duration.ofSeconds(30);

        @BeforeEach
        void storeAQueuedIncident() {
            store.put(open(new Queued(T0)));
        }

        @Test
        void aNewOrderIsLinked() {
            assertEquals(List.of(new RelayOutcome.Linked(INCIDENT_ID, CORRELATION_ID, 1, FIRST_ORDER)), sweep());
            assertEquals(new MaintenanceRelay.Linked(FIRST_ORDER, 1), storedRelay());
            assertEquals(List.of(CORRELATION_ID), maintenance.correlationIds());
            assertEquals(List.of(), sweep());
        }

        @Test
        void theAttemptIsStoredBeforeCallingMaintenance() {
            maintenance.beforeReplying(() ->
                    assertEquals(new Sending(1, T0.plus(LEASE), Optional.empty()), storedRelay()));
            sweep();
            assertEquals(1, maintenance.requests().size());
        }

        @Test
        void anOrderThatWasAlreadyActiveIsLinked() {
            maintenance.replyWith(new OpenOrderReply.ActiveOrder(ORDER_ID));
            assertEquals(List.of(new RelayOutcome.Linked(INCIDENT_ID, CORRELATION_ID, 1, ORDER_ID)), sweep());
        }

        @Test
        void anUnidentifiedActiveOrderIsLookedUp() {
            maintenance.replyWith(new OpenOrderReply.ActiveOrderUnidentified());
            maintenance.findActiveWith(new ActiveOrderReply.OrderFound(ORDER_ID));
            sweep();
            assertEquals(new MaintenanceRelay.Linked(ORDER_ID, 1), storedRelay());
            assertEquals(List.of(CORRELATION_ID, CORRELATION_ID), maintenance.correlationIds());
        }

        @Test
        void anActiveOrderClosedBeforeTheLookupIsATransientFailure() {
            maintenance.replyWith(new OpenOrderReply.ActiveOrderUnidentified());
            assertWillRetry("The active maintenance order was closed before it could be identified");
            clock.advance(FIRST_WAIT);
            sweep();
            assertEquals(new MaintenanceRelay.Linked(FIRST_ORDER, 2), storedRelay());
        }

        @Test
        void theLookupCanFailLikeAnyOtherCall() {
            maintenance.replyWith(
                    new OpenOrderReply.ActiveOrderUnidentified(), new OpenOrderReply.ActiveOrderUnidentified());
            maintenance.findActiveWith(new MaintenanceFailure.Unreachable());
            assertWillRetry("maintenance is unreachable");
            maintenance.findActiveWith(new MaintenanceFailure.Refused("forbidden"));
            clock.advance(FIRST_WAIT);
            sweep();
            assertEquals(
                    new MaintenanceRelay.Failed(2, new RelayError("maintenance refused the request: forbidden")),
                    storedRelay());
        }

        @ParameterizedTest
        @MethodSource("transientFailures")
        void aTransientFailureWaitsForTheNextAttempt(MaintenanceFailure failure, String error) {
            maintenance.replyWith(failure);
            assertWillRetry(error);
            assertEquals(List.of(), sweep());
            clock.advance(FIRST_WAIT);
            sweep();
            assertEquals(new MaintenanceRelay.Linked(FIRST_ORDER, 2), storedRelay());
        }

        private static Stream<Arguments> transientFailures() {
            return Stream.of(
                    arguments(new MaintenanceFailure.Overloaded(), "maintenance is overloaded"),
                    arguments(new MaintenanceFailure.ServerFailure(), "maintenance failed internally"),
                    arguments(new MaintenanceFailure.Unreachable(), "maintenance is unreachable"),
                    arguments(new MaintenanceFailure.UnreadableReply(), "maintenance sent an unreadable reply"));
        }

        @Test
        void aRefusalFailsAtOnce() {
            maintenance.replyWith(new MaintenanceFailure.Refused("invalid token"));
            RelayError error = new RelayError("maintenance refused the request: invalid token");
            assertEquals(List.of(new RelayOutcome.Failed(INCIDENT_ID, CORRELATION_ID, 1, error)), sweep());
            assertEquals(new MaintenanceRelay.Failed(1, error), storedRelay());
        }

        @Test
        void theFifthTransientFailureIsTheLast() {
            for (int attempt = 1; attempt <= 5; attempt++) {
                maintenance.replyWith(new MaintenanceFailure.Unreachable());
                sweep();
                clock.advance(Duration.ofMinutes(4));
            }
            assertEquals(new MaintenanceRelay.Failed(5, ERROR), storedRelay());
            assertEquals(List.of(), sweep());
            assertEquals(5, maintenance.requests().size());
            assertEquals(1, maintenance.requests().stream().distinct().count());
        }

        @Test
        void theLimitCapsTheRelaysOfOneSweep() {
            for (int number = 1; number <= 3; number++) {
                store.put(open(new IncidentId("inc-" + number), new Queued(T0)));
            }
            assertEquals(3, sweep(3).size());
            assertEquals(1, sweep(3).size());
            assertEquals(4, maintenance.createdOrders());
        }

        private void assertWillRetry(String error) {
            RelayError expected = new RelayError(error);
            assertEquals(
                    List.of(new RelayOutcome.WillRetry(
                            INCIDENT_ID, CORRELATION_ID, 1, expected, T0.plus(FIRST_WAIT))),
                    sweep());
            assertEquals(new Waiting(1, expected, T0.plus(FIRST_WAIT)), storedRelay());
        }
    }

    /** Cada resultado se entrega en cuanto se guarda: un `FAILED` no vuelve a salir en otro barrido. */
    @Nested
    class OutcomeDelivery {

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
}
