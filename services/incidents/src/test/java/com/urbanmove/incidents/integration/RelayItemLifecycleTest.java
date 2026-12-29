package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.IncidentSamples.REASON;
import static com.urbanmove.incidents.IncidentSamples.RESOLUTION;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.urbanmove.incidents.architecture.model.incident.IncidentAction;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Failed;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Linked;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.model.relay.Pending.Relaunched;
import com.urbanmove.incidents.architecture.model.relay.Pending.Sending;
import com.urbanmove.incidents.architecture.model.relay.Pending.Waiting;
import com.urbanmove.incidents.architecture.model.relay.Pending;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import com.urbanmove.incidents.architecture.ports.out.maintenance.OpenOrderReply;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** `RELAY#` existe, con el vencimiento actual, si y solo si el relé de la incidencia está pendiente. */
class RelayItemLifecycleTest extends DynamoScenario {

    private static final MaintenanceFailure REFUSED = new MaintenanceFailure.Refused("forbidden");

    @Test
    void theRelayStaysQueuedUntilItsOrderIsLinked() {
        report(IncidentType.WithOrder.BREAKDOWN);
        assertRelay(Queued.class);
        maintenance.replyWith(new MaintenanceFailure.Unreachable());
        maintenance.beforeReplying(() -> assertRelay(Sending.class));
        sweep();
        assertRelay(Waiting.class);
        clock.advance(Duration.ofSeconds(30));
        sweep();
        assertRelay(Linked.class);
        act(new IncidentAction.Start());
        act(new IncidentAction.Resolve(RESOLUTION));
        assertRelay(Linked.class);
    }

    @Test
    void aRelaunchedRelayReturnsToTheQueueAndSurvivesTheClosing() {
        report(IncidentType.WithOrder.BREAKDOWN);
        maintenance.replyWith(REFUSED, new OpenOrderReply.ActiveOrder(ORDER_ID));
        sweep();
        assertRelay(Failed.class);
        act(new IncidentAction.RetryRelay());
        assertRelay(Relaunched.class);
        act(new IncidentAction.Reject(REASON));
        assertRelay(Relaunched.class);
        sweep();
        assertRelay(Linked.class);
    }

    @Test
    void closingCancelsARelayThatWasNeverSent() {
        report(IncidentType.WithOrder.VANDALISM);
        act(new IncidentAction.Start());
        assertRelay(Queued.class);
        act(new IncidentAction.Resolve(RESOLUTION));
        assertRelay(NotApplicable.class);
    }

    @Test
    void anIncidentWithoutOrderNeverHasARelay() {
        report(IncidentType.WithoutOrder.MISSING_VEHICLE);
        assertRelay(NotApplicable.class);
        act(new IncidentAction.Start());
        assertRelay(NotApplicable.class);
    }

    @Test
    void eachOperationStoresItsKeyFor24Hours() {
        report(IncidentType.WithoutOrder.MISSING_VEHICLE);
        act(new IncidentAction.Start());
        var expirations = table.items().entrySet().stream()
                .filter(item -> item.getValue().containsKey("expiresAt"))
                .toList();
        assertEquals(2, expirations.size());
        String tomorrow = Long.toString(T0.plus(Duration.ofHours(24)).getEpochSecond());
        expirations.forEach(item -> {
            assertEquals("IDEMPOTENCY", item.getKey().split("#")[0]);
            assertEquals(AttributeValue.fromN(tomorrow), item.getValue().get("expiresAt"));
        });
    }

    private void act(IncidentAction action) {
        assertInstanceOf(PerformIncidentAction.Outcome.Applied.class, perform(action));
    }

    private void assertRelay(Class<? extends MaintenanceRelay> expected) {
        MaintenanceRelay relay = assertInstanceOf(expected, stored().relay());
        Optional<String> position = Optional.ofNullable(table.items().get("RELAY#" + INCIDENT_ID.value()))
                .map(item -> item.get("gsi1sk").s());
        assertEquals(relay instanceof Pending pending ? Optional.of(positionOf(pending)) : Optional.empty(), position);
    }

    private static String positionOf(Pending pending) {
        Instant dueAt = pending.dueAt().truncatedTo(ChronoUnit.MILLIS);
        return dueAt + "#" + INCIDENT_ID.value();
    }
}
