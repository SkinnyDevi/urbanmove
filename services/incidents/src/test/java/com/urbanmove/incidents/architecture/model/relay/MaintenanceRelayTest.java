package com.urbanmove.incidents.architecture.model.relay;

import static com.urbanmove.incidents.unit.IncidentSamples.ERROR;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.POLICY;
import static com.urbanmove.incidents.unit.IncidentSamples.REASON;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.report;
import static com.urbanmove.incidents.unit.IncidentSamples.resolved;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.TransitionTable;
import com.urbanmove.incidents.architecture.model.TransitionResult;
import com.urbanmove.incidents.architecture.model.incident.ActionRejection;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Incident.RelayClaim;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult.OrderObtained;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult.PermanentFailure;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult.TransientFailure;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Failed;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Linked;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.model.relay.Pending.Relaunched;
import com.urbanmove.incidents.architecture.model.relay.Pending.Sending;
import com.urbanmove.incidents.architecture.model.relay.Pending.Waiting;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.LongUnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/** Estados del relé: matriz de operaciones, recuento de intentos, resultados tardíos y política de reintentos. */
class MaintenanceRelayTest {

    /** `=` no cambia; `-` se rechaza; el resultado que llega es el del intento `SENDING`. */
    private static final TransitionTable TABLE = TransitionTable.parse("""
                           CLOSE          CLAIM_DUE  CLAIM_EARLY  ORDER   TRANSIENT  PERMANENT  RELAUNCH
            NotApplicable  =              =          =            =       =          =          -
            Queued         NotApplicable  Sending    =            Linked  =          =          -
            Sending        =              Sending    =            Linked  Waiting    Failed     -
            Waiting        =              Sending    =            Linked  =          =          -
            Relaunched     =              Sending    =            Linked  =          =          -
            Linked         =              =          =            =       =          =          -
            Failed         =              =          =            Linked  =          =          Relaunched
            """);
    private static final Instant DUE = T0.plusSeconds(100);
    private static final Sending SENDING = new Sending(2, DUE, Optional.of(ERROR));
    private static final Map<String, MaintenanceRelay> RELAYS = Stream.of(
                    new NotApplicable(), new Queued(DUE), SENDING, new Waiting(2, ERROR, DUE),
                    new Relaunched(DUE), new Linked(new MaintenanceOrderId("mnt-0001"), 1), new Failed(5, ERROR))
            .collect(Collectors.toMap(relay -> relay.getClass().getSimpleName(), Function.identity()));

    private static final Instant LEASE_END = T0.plusSeconds(30);
    private static final RelayError OLD_ERROR = new RelayError("maintenance is overloaded");
    private static final Sending LATE = new Sending(1, T0.minusSeconds(60), Optional.empty());

    private static final LongUnaryOperator LONGEST = longest -> longest;
    private static final Duration SECOND = Duration.ofSeconds(1);

    @Test
    void theTableCoversEveryRelayAndOperation() {
        assertEquals(TransitionTable.concreteTypes(MaintenanceRelay.class), new TreeSet<>(TABLE.states()));
        assertEquals(Stream.of(Operation.values()).map(Operation::name).toList(), TABLE.operations());
    }

    @ParameterizedTest(name = "{0} --{1}--> {2}")
    @MethodSource("cells")
    @DisplayName("Estado del relé y operación")
    void everyOperationOnEveryRelay(String state, Operation operation, String expected) {
        MaintenanceRelay before = RELAYS.get(state);
        String actual = apply(operation, before)
                .map(after -> after.equals(before) ? "=" : after.getClass().getSimpleName())
                .orElse("-");
        assertEquals(expected, actual);
    }

    private static Stream<Arguments> cells() {
        return TABLE.cells();
    }

    private static Optional<MaintenanceRelay> apply(Operation operation, MaintenanceRelay relay) {
        Incident incident = incidentWith(relay);
        return switch (operation) {
            case CLOSE -> relayAfter(incident.reject(REASON, DUE));
            case CLAIM_DUE -> Optional.of(claim(incident, DUE));
            case CLAIM_EARLY -> Optional.of(claim(incident, DUE.minusMillis(1)));
            case ORDER -> Optional.of(settle(relay, new OrderObtained(ORDER_ID)));
            case TRANSIENT -> Optional.of(settle(relay, new TransientFailure(ERROR)));
            case PERMANENT -> Optional.of(settle(relay, new PermanentFailure(ERROR)));
            case RELAUNCH -> relayAfter(incident.retryRelay(DUE));
        };
    }

    private static Incident incidentWith(MaintenanceRelay relay) {
        IncidentType type = relay instanceof NotApplicable
                ? IncidentType.WithoutOrder.MISSING_VEHICLE
                : IncidentType.WithOrder.BREAKDOWN;
        return new Open(report(type), relay, 1);
    }

    private static MaintenanceRelay settle(MaintenanceRelay relay, DeliveryResult result) {
        return relay.settle(SENDING, result, DUE, POLICY);
    }

    private static MaintenanceRelay claim(Incident incident, Instant now) {
        return switch (incident.claimRelay(now, POLICY)) {
            case RelayClaim.Claimed claimed -> claimed.incident().relay();
            case RelayClaim.Exhausted exhausted -> exhausted.incident().relay();
            case RelayClaim.NotClaimable ignored -> incident.relay();
        };
    }

    private static Optional<MaintenanceRelay> relayAfter(TransitionResult<Incident, ActionRejection> result) {
        return switch (result) {
            case TransitionResult.Transitioned<Incident, ActionRejection>(var after) -> Optional.of(after.relay());
            case TransitionResult.Rejected<Incident, ActionRejection> ignored -> Optional.empty();
        };
    }

    @Test
    void aClaimCountsTheAttemptBeforeSendingIt() {
        assertClaimed(new Sending(1, LEASE_END, Optional.empty()), new Queued(T0));
        assertClaimed(new Sending(1, LEASE_END, Optional.empty()), new Relaunched(T0));
        assertClaimed(new Sending(4, LEASE_END, Optional.of(ERROR)), new Waiting(3, ERROR, T0));
        assertClaimed(new Sending(5, LEASE_END, Optional.of(ERROR)), new Sending(4, T0, Optional.of(ERROR)));
    }

    private static void assertClaimed(Sending expected, Pending pending) {
        assertEquals(new Pending.ClaimResult.Claimed(expected), pending.claim(T0, POLICY));
    }

    @Test
    void anExpiredLastAttemptFailsInsteadOfBeingSentAgain() {
        RelayError noReply = new RelayError("Attempt 5 ended without a recorded reply");
        assertEquals(
                new Pending.ClaimResult.Exhausted(new Failed(5, noReply)),
                new Sending(5, T0, Optional.empty()).claim(T0, POLICY));
        assertEquals(
                new Pending.ClaimResult.Exhausted(new Failed(5, ERROR)),
                new Sending(5, T0, Optional.of(ERROR)).claim(T0, POLICY));
    }

    @Test
    void aClosedIncidentStillClaimsItsRelay() {
        Sending sending = new Sending(3, LEASE_END, Optional.of(ERROR));
        RelayClaim claim = resolved(new Waiting(2, ERROR, T0)).claimRelay(T0, POLICY);
        assertEquals(
                resolved(sending).withRelay(sending),
                assertInstanceOf(RelayClaim.Claimed.class, claim).incident());
    }

    @Test
    void transientFailuresWaitUntilTheFifthAttempt() {
        Sending fourth = new Sending(4, LEASE_END, Optional.of(OLD_ERROR));
        Sending fifth = new Sending(5, LEASE_END, Optional.of(OLD_ERROR));
        TransientFailure failure = new TransientFailure(ERROR);
        assertEquals(new Waiting(4, ERROR, T0.plusSeconds(240)), fourth.settle(fourth, failure, T0, POLICY));
        assertEquals(new Failed(5, ERROR), fifth.settle(fifth, failure, T0, POLICY));
    }

    @Test
    void aPermanentFailureStopsAtTheFirstAttempt() {
        Sending first = new Sending(1, LEASE_END, Optional.empty());
        assertEquals(new Failed(1, ERROR), first.settle(first, new PermanentFailure(ERROR), T0, POLICY));
    }

    @ParameterizedTest
    @MethodSource("relaysThatMovedOn")
    void aLateOrderIsLinkedKeepingTheCurrentAttempts(MaintenanceRelay current) {
        assertEquals(
                new Linked(ORDER_ID, current.attempts()),
                current.settle(LATE, new OrderObtained(ORDER_ID), T0, POLICY));
    }

    @ParameterizedTest
    @MethodSource("relaysThatMovedOn")
    void aLateFailureIsIgnored(MaintenanceRelay current) {
        assertEquals(current, current.settle(LATE, new TransientFailure(OLD_ERROR), T0, POLICY));
        assertEquals(current, current.settle(LATE, new PermanentFailure(OLD_ERROR), T0, POLICY));
    }

    private static Stream<MaintenanceRelay> relaysThatMovedOn() {
        return Stream.of(
                new Sending(2, LEASE_END, Optional.empty()),
                new Sending(1, LEASE_END, Optional.empty()),
                new Waiting(2, ERROR, T0),
                new Relaunched(T0),
                new Failed(5, ERROR));
    }

    @Test
    void attemptsAreNeverBelowTheirMinimum() {
        assertThrows(IllegalArgumentException.class, () -> new Sending(0, T0, Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> new Waiting(0, ERROR, T0));
        assertThrows(IllegalArgumentException.class, () -> new Failed(0, ERROR));
        assertThrows(IllegalArgumentException.class, () -> new Linked(ORDER_ID, -1));
    }

    @ParameterizedTest
    @CsvSource({"1, 30", "2, 60", "3, 120", "4, 240", "5, 300", "6, 300", "1000, 300"})
    void theLongestWaitDoublesUpToFiveMinutes(int failedAttempt, long seconds) {
        assertEquals(T0.plusSeconds(seconds), RetryPolicy.standard(LONGEST).retryAt(failedAttempt, T0));
    }

    @Test
    void theJitterChoosesTheWholeWait() {
        assertEquals(T0, RetryPolicy.standard(longest -> 0).retryAt(3, T0));
        assertEquals(T0.plusMillis(30_000), RetryPolicy.standard(longest -> longest / 4).retryAt(3, T0));
    }

    @Test
    void theStandardPolicyAllowsFiveAttemptsWithAThirtySecondLease() {
        RetryPolicy policy = RetryPolicy.standard(LONGEST);
        assertFalse(policy.isExhaustedAfter(4));
        assertTrue(policy.isExhaustedAfter(5));
        assertEquals(T0.plusSeconds(30), policy.leaseFrom(T0));
    }

    @Test
    void impossiblePoliciesAreRejected() {
        assertInvalid(0, SECOND, SECOND, SECOND);
        assertInvalid(1, Duration.ZERO, SECOND, SECOND);
        assertInvalid(1, SECOND, Duration.ofMillis(999), SECOND);
        assertInvalid(1, SECOND, SECOND, Duration.ZERO);
    }

    private static void assertInvalid(int maxAttempts, Duration baseDelay, Duration maxDelay, Duration lease) {
        assertThrows(
                IllegalArgumentException.class,
                () -> new RetryPolicy(maxAttempts, baseDelay, maxDelay, lease, LONGEST));
    }

    /** Operaciones que pueden cambiar un relé. */
    private enum Operation {
        CLOSE, CLAIM_DUE, CLAIM_EARLY, ORDER, TRANSIENT, PERMANENT, RELAUNCH
    }
}
