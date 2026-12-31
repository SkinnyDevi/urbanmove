package com.urbanmove.incidents.architecture.usecases.relay;

import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.IncidentReport;
import com.urbanmove.incidents.architecture.model.relay.DeliveryResult;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Failed;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Linked;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Pending;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.RetryPolicy;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Sending;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Waiting;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.architecture.ports.out.Lookup;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue;
import java.time.Clock;

/** Guarda el resultado de un envío sobre la incidencia más reciente, sin pisar cambios simultáneos. */
final class DeliveryRecorder {

    private static final int MAX_WRITES = 5;

    private final IncidentReader reader;
    private final RelayQueue queue;
    private final RetryPolicy policy;
    private final Clock clock;

    DeliveryRecorder(IncidentReader reader, RelayQueue queue, RetryPolicy policy, Clock clock) {
        this.reader = reader;
        this.queue = queue;
        this.policy = policy;
        this.clock = clock;
    }

    RelayOutcome save(IncidentReport report, Sending sent, DeliveryResult result) {
        RelayOutcome superseded = new RelayOutcome.Superseded(
                report.incidentId(), report.correlationId(), sent.attempt(), result);
        for (int write = 1; write <= MAX_WRITES; write++) {
            if (!(reader.findById(report.incidentId()) instanceof Lookup.Found<Incident>(var current))) {
                break;
            }
            MaintenanceRelay settled = current.relay().settle(sent, result, clock.instant(), policy);
            if (settled.equals(current.relay())) {
                return superseded;
            }
            if (queue.save(current.withRelay(settled), current.version()) instanceof RelayQueue.SaveResult.Saved) {
                return outcomeOf(report, settled, superseded);
            }
        }
        return new RelayOutcome.NotRecorded(report.incidentId(), report.correlationId(), sent.attempt(), result);
    }

    private static RelayOutcome outcomeOf(
            IncidentReport report, MaintenanceRelay settled, RelayOutcome superseded) {
        return switch (settled) {
            case Linked(var orderId, var attempts) ->
                    new RelayOutcome.Linked(report.incidentId(), report.correlationId(), attempts, orderId);
            case Waiting(var attempts, var error, var retryAt) -> new RelayOutcome.WillRetry(
                    report.incidentId(), report.correlationId(), attempts, error, retryAt);
            case Failed(var attempts, var error) ->
                    new RelayOutcome.Failed(report.incidentId(), report.correlationId(), attempts, error);
            case Pending ignored -> superseded;
            case NotApplicable ignored -> superseded;
        };
    }
}
