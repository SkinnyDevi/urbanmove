package com.urbanmove.incidents.architecture.model.relay;

import static com.urbanmove.incidents.IncidentSamples.ERROR;
import static com.urbanmove.incidents.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.IncidentSamples.POLICY;
import static com.urbanmove.incidents.IncidentSamples.REASON;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.report;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.incidents.SealedHierarchies;
import com.urbanmove.incidents.TransitionTable;
import com.urbanmove.incidents.architecture.model.TransitionResult;
import com.urbanmove.incidents.architecture.model.incident.ActionRejection;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.Open;
import com.urbanmove.incidents.architecture.model.incident.RelayClaim;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Matriz completa de estado del relé y operación; el resultado que llega es el del intento `SENDING`. */
class RelayMatrixTest {

    /** `=` no cambia; `-` se rechaza. */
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

    @Test
    void theTableCoversEveryRelayAndOperation() {
        assertEquals(SealedHierarchies.concreteTypes(MaintenanceRelay.class), new TreeSet<>(TABLE.states()));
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
            case ORDER -> Optional.of(settle(relay, new DeliveryResult.OrderObtained(ORDER_ID)));
            case TRANSIENT -> Optional.of(settle(relay, new DeliveryResult.TransientFailure(ERROR)));
            case PERMANENT -> Optional.of(settle(relay, new DeliveryResult.PermanentFailure(ERROR)));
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

    /** Operaciones que pueden cambiar un relé. */
    private enum Operation {
        CLOSE, CLAIM_DUE, CLAIM_EARLY, ORDER, TRANSIENT, PERMANENT, RELAUNCH
    }
}
