package com.urbanmove.incidents.architecture.model.incident;

import static com.urbanmove.incidents.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.IncidentSamples.REASON;
import static com.urbanmove.incidents.IncidentSamples.RESOLUTION;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.IncidentSamples.assigned;
import static com.urbanmove.incidents.IncidentSamples.rejected;
import static com.urbanmove.incidents.IncidentSamples.report;
import static com.urbanmove.incidents.IncidentSamples.resolved;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.incidents.architecture.model.relay.Linked;
import com.urbanmove.incidents.architecture.model.relay.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.Queued;
import java.time.Instant;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Estados ilegales que los constructores no dejan crear. */
class IncidentInvariantsTest {

    private static final IncidentReport BREAKDOWN = report(IncidentType.WithOrder.BREAKDOWN);
    private static final IncidentReport MISSING = report(IncidentType.WithoutOrder.MISSING_VEHICLE);
    private static final Linked LINKED = new Linked(ORDER_ID, 1);
    private static final NotApplicable NONE = new NotApplicable();
    private static final Instant BEFORE_REPORT = T0.minusMillis(1);
    private static final Assigned EARLY = new Assigned(TECHNICIAN.userId(), BEFORE_REPORT);
    private static final Instant BEFORE_START = assigned().startedAt().minusMillis(1);

    @ParameterizedTest
    @MethodSource
    void versionsStartAtOne(Executable creation) {
        assertThrows(IllegalArgumentException.class, creation);
    }

    private static Stream<Executable> versionsStartAtOne() {
        return Stream.of(
                () -> new Open(BREAKDOWN, LINKED, 0),
                () -> new InProgress(BREAKDOWN, assigned(), LINKED, 0),
                () -> new Resolved(BREAKDOWN, assigned(), RESOLUTION, assigned().startedAt(), LINKED, 0),
                () -> new Rejected(BREAKDOWN, new Unassigned(), REASON, T0, LINKED, 0));
    }

    @ParameterizedTest
    @MethodSource
    void datesNeverGoBack(Executable creation) {
        assertThrows(IllegalArgumentException.class, creation);
    }

    private static Stream<Executable> datesNeverGoBack() {
        return Stream.of(
                () -> new InProgress(BREAKDOWN, EARLY, LINKED, 1),
                () -> new Resolved(BREAKDOWN, EARLY, RESOLUTION, T0, LINKED, 1),
                () -> new Resolved(BREAKDOWN, assigned(), RESOLUTION, BEFORE_START, LINKED, 1),
                () -> new Rejected(BREAKDOWN, EARLY, REASON, T0, LINKED, 1),
                () -> new Rejected(BREAKDOWN, assigned(), REASON, BEFORE_START, LINKED, 1),
                () -> new Rejected(BREAKDOWN, new Unassigned(), REASON, BEFORE_REPORT, LINKED, 1));
    }

    @ParameterizedTest
    @MethodSource
    void theRelayMatchesTheIncidentType(Executable creation) {
        assertThrows(IllegalArgumentException.class, creation);
    }

    private static Stream<Executable> theRelayMatchesTheIncidentType() {
        return Stream.of(
                () -> new Open(BREAKDOWN, NONE, 1),
                () -> new InProgress(BREAKDOWN, assigned(), NONE, 1),
                () -> new Open(MISSING, LINKED, 1),
                () -> new InProgress(MISSING, assigned(), LINKED, 1),
                () -> new Resolved(MISSING, assigned(), RESOLUTION, assigned().startedAt(), LINKED, 1),
                () -> new Rejected(MISSING, new Unassigned(), REASON, T0, LINKED, 1));
    }

    @ParameterizedTest
    @MethodSource
    void aClosedIncidentNeverHasARelayThatWasNeverSent(Executable creation) {
        assertThrows(IllegalArgumentException.class, creation);
    }

    private static Stream<Executable> aClosedIncidentNeverHasARelayThatWasNeverSent() {
        Queued queued = new Queued(T0);
        return Stream.of(
                () -> new Resolved(BREAKDOWN, assigned(), RESOLUTION, assigned().startedAt(), queued, 1),
                () -> new Rejected(BREAKDOWN, new Unassigned(), REASON, T0, queued, 1),
                () -> resolved(LINKED).withRelay(queued),
                () -> rejected(LINKED).withRelay(queued));
    }

    @Test
    void aClosedIncidentMayHaveItsRelayCancelled() {
        assertDoesNotThrow(() -> new Rejected(BREAKDOWN, new Unassigned(), REASON, T0, NONE, 1));
        assertDoesNotThrow(
                () -> new Resolved(BREAKDOWN, assigned(), RESOLUTION, assigned().startedAt(), NONE, 1));
    }
}
