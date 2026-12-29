package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.relay.Queued;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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

    @Test
    void aStoredFailureIsReceivedEvenIfTheNextRelayCrashes() {
        duringTheSecondCall(() -> {
            throw new IllegalStateException("unexpected");
        });
        assertEquals(
                "unexpected",
                assertThrows(IllegalStateException.class, () -> sweepInto(received, 10)).getMessage());
        assertEquals(List.of(FIRST_FAILED), received);
        assertEquals(List.of(), sweep());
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
}
