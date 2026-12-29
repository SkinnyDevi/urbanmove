package com.urbanmove.incidents.architecture.model.incident;

import static com.urbanmove.incidents.IncidentSamples.ERROR;
import static com.urbanmove.incidents.IncidentSamples.REASON;
import static com.urbanmove.incidents.IncidentSamples.RESOLUTION;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.IncidentSamples.inProgress;
import static com.urbanmove.incidents.IncidentSamples.open;
import static com.urbanmove.incidents.IncidentSamples.rejected;
import static com.urbanmove.incidents.IncidentSamples.resolved;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.urbanmove.incidents.SealedHierarchies;
import com.urbanmove.incidents.TransitionTable;
import com.urbanmove.incidents.architecture.model.TransitionResult;
import com.urbanmove.incidents.architecture.model.incident.ActionRejection.Cause;
import com.urbanmove.incidents.architecture.model.relay.Failed;
import java.time.Instant;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Matriz completa de estado de la incidencia y acción, con el relé fallido para que se pueda relanzar. */
class IncidentMatrixTest {

    private static final TransitionTable TABLE = TransitionTable.parse("""
                        Start       Resolve   Reject    RetryRelay
            Open        InProgress  -         Rejected  Open
            InProgress  -           Resolved  Rejected  InProgress
            Resolved    -           -         -         -
            Rejected    -           -         -         -
            """);
    private static final Failed FAILED = new Failed(5, ERROR);
    private static final Instant NOW = T0.plusSeconds(600);

    private static final Map<String, Incident> STATES =
            byName(open(FAILED), inProgress(FAILED), resolved(FAILED), rejected(FAILED));
    private static final Map<String, IncidentAction> ACTIONS = byName(
            new IncidentAction.Start(),
            new IncidentAction.Resolve(RESOLUTION),
            new IncidentAction.Reject(REASON),
            new IncidentAction.RetryRelay());

    @Test
    void theTableCoversEveryStateAndAction() {
        assertEquals(SealedHierarchies.concreteTypes(Incident.class), new TreeSet<>(TABLE.states()));
        assertEquals(SealedHierarchies.concreteTypes(IncidentAction.class), new TreeSet<>(TABLE.operations()));
    }

    @ParameterizedTest(name = "{0} --{1}--> {2}")
    @MethodSource("cells")
    @DisplayName("Estado de la incidencia y acción")
    void everyActionInEveryState(String state, String actionName, String expected) {
        Incident before = STATES.get(state);
        IncidentAction action = ACTIONS.get(actionName);
        TransitionResult<Incident, ActionRejection> result =
                before.perform(action, TECHNICIAN.userId(), NOW);
        if (expected.equals("-")) {
            assertEquals(
                    new TransitionResult.Rejected<>(new ActionRejection(action, Cause.INCIDENT_STATE)), result);
            return;
        }
        Incident after = (Incident) assertInstanceOf(TransitionResult.Transitioned.class, result).value();
        assertEquals(expected, after.getClass().getSimpleName());
        assertEquals(before.version() + 1, after.version());
        assertEquals(before.report(), after.report());
    }

    private static Stream<Arguments> cells() {
        return TABLE.cells();
    }

    @SafeVarargs
    private static <T> Map<String, T> byName(T... samples) {
        return Stream.of(samples)
                .collect(Collectors.toMap(sample -> sample.getClass().getSimpleName(), Function.identity()));
    }
}
