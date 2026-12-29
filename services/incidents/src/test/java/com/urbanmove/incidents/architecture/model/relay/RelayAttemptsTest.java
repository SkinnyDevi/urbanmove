package com.urbanmove.incidents.architecture.model.relay;

import static com.urbanmove.incidents.IncidentSamples.ERROR;
import static com.urbanmove.incidents.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.IncidentSamples.POLICY;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.resolved;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.incidents.architecture.model.incident.RelayClaim;
import com.urbanmove.incidents.architecture.model.relay.DeliveryResult.OrderObtained;
import com.urbanmove.incidents.architecture.model.relay.DeliveryResult.PermanentFailure;
import com.urbanmove.incidents.architecture.model.relay.DeliveryResult.TransientFailure;
import java.time.Instant;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Recuento de intentos, lease y resultados tardíos del relé. */
class RelayAttemptsTest {

    private static final Instant LEASE_END = T0.plusSeconds(30);
    private static final RelayError OLD_ERROR = new RelayError("maintenance is overloaded");
    private static final Sending LATE = new Sending(1, T0.minusSeconds(60), Optional.empty());

    @Test
    void aClaimCountsTheAttemptBeforeSendingIt() {
        assertClaimed(new Sending(1, LEASE_END, Optional.empty()), new Queued(T0));
        assertClaimed(new Sending(1, LEASE_END, Optional.empty()), new Relaunched(T0));
        assertClaimed(new Sending(4, LEASE_END, Optional.of(ERROR)), new Waiting(3, ERROR, T0));
        assertClaimed(new Sending(5, LEASE_END, Optional.of(ERROR)), new Sending(4, T0, Optional.of(ERROR)));
    }

    @Test
    void anExpiredLastAttemptFailsInsteadOfBeingSentAgain() {
        RelayError noReply = new RelayError("Attempt 5 ended without a recorded reply");
        assertEquals(
                new ClaimResult.Exhausted(new Failed(5, noReply)),
                new Sending(5, T0, Optional.empty()).claim(T0, POLICY));
        assertEquals(
                new ClaimResult.Exhausted(new Failed(5, ERROR)),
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

    private static void assertClaimed(Sending expected, Pending pending) {
        assertEquals(new ClaimResult.Claimed(expected), pending.claim(T0, POLICY));
    }
}
