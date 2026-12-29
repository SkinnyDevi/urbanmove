package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.IncidentSamples.ERROR;
import static com.urbanmove.incidents.IncidentSamples.REASON;
import static com.urbanmove.incidents.IncidentSamples.RESOLUTION;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.inProgress;
import static com.urbanmove.incidents.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.urbanmove.incidents.architecture.model.incident.Incident.Rejected;
import com.urbanmove.incidents.architecture.model.incident.Incident.Resolved;
import com.urbanmove.incidents.architecture.model.incident.IncidentAction;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Failed;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Linked;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.model.relay.Pending.Relaunched;
import com.urbanmove.incidents.architecture.model.relay.Pending.Waiting;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Cierre de la incidencia según si su relé se ha enviado alguna vez. */
class ClosingWithPendingRelayTest extends RelayTestSupport {

    private static final IncidentAction REJECT = new IncidentAction.Reject(REASON);
    private static final IncidentAction RESOLVE = new IncidentAction.Resolve(RESOLUTION);
    private static final MaintenanceOrderId FIRST_ORDER = new MaintenanceOrderId("mnt-1");

    @Test
    void aRelayThatWasNeverSentIsCancelled() {
        store.put(open(new Queued(T0)));
        assertEquals(new NotApplicable(), assertInstanceOf(Rejected.class, perform(REJECT)).relay());
        store.put(inProgress(new Queued(T0)));
        assertEquals(new NotApplicable(), assertInstanceOf(Resolved.class, perform(RESOLVE)).relay());
        assertEquals(List.of(), sweep());
        assertEquals(0, maintenance.requests().size());
    }

    @Test
    void aRelayThatWasSentContinuesUntilItIsLinked() {
        store.put(inProgress(new Queued(T0)));
        maintenance.replyWith(new MaintenanceFailure.ServerFailure());
        sweep();
        assertInstanceOf(Waiting.class, perform(RESOLVE).relay());
        clock.advance(Duration.ofSeconds(30));
        sweep();
        Resolved resolved = assertInstanceOf(Resolved.class, store.only());
        assertEquals(new Linked(FIRST_ORDER, 2), resolved.relay());
        assertEquals(RESOLUTION, resolved.resolution());
    }

    @Test
    void aRelayThatWasSentContinuesUntilItFails() {
        store.put(open(new Waiting(4, ERROR, T0)));
        perform(REJECT);
        maintenance.replyWith(new MaintenanceFailure.Unreachable());
        sweep();
        assertEquals(new Failed(5, ERROR), assertInstanceOf(Rejected.class, store.only()).relay());
    }

    @Test
    void aRelaunchedRelayContinuesEvenWithZeroAttempts() {
        store.put(open(new Failed(5, ERROR)));
        perform(new IncidentAction.RetryRelay());
        assertEquals(new Relaunched(T0), perform(REJECT).relay());
        sweep();
        assertEquals(new Linked(FIRST_ORDER, 1), assertInstanceOf(Rejected.class, store.only()).relay());
    }

    @Test
    void closingWhileTheRelayIsBeingSentKeepsTheOrder() {
        store.put(open(new Queued(T0)));
        maintenance.beforeReplying(() -> perform(REJECT));
        sweep();
        assertEquals(new Linked(FIRST_ORDER, 1), assertInstanceOf(Rejected.class, store.only()).relay());
    }

    @Test
    void closingJustBeforeTheClaimPreventsTheCall() {
        store.put(open(new Queued(T0)));
        store.beforeNextWrite(() -> perform(REJECT));
        sweep();
        assertEquals(new NotApplicable(), storedRelay());
        assertEquals(0, maintenance.requests().size());
    }

    @Test
    void closingJustAfterTheClaimDoesNotCancelTheRelay() {
        store.put(open(new Queued(T0)));
        store.beforeNextWrite(this::sweep);
        assertEquals(new Linked(FIRST_ORDER, 1), assertInstanceOf(Rejected.class, perform(REJECT)).relay());
    }
}
