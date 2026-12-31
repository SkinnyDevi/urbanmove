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
import com.urbanmove.incidents.architecture.usecases.OptimisticWrites;
import java.time.Clock;
import java.util.Optional;

/** Guarda el resultado de un envío sobre la incidencia más reciente, sin pisar cambios simultáneos. */
final class DeliveryRecorder {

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
        return OptimisticWrites.retry(
                () -> attempt(report, sent, result), () -> notRecorded(report, sent, result));
    }

    /** Vacío si otra escritura se adelantó y hay que releer. */
    private Optional<RelayOutcome> attempt(IncidentReport report, Sending sent, DeliveryResult result) {
        return switch (reader.findById(report.incidentId())) {
            case Lookup.Found<Incident>(var current) -> settle(current, report, sent, result);
            case Lookup.NotFound<Incident> ignored -> Optional.of(notRecorded(report, sent, result));
        };
    }

    private Optional<RelayOutcome> settle(
            Incident current, IncidentReport report, Sending sent, DeliveryResult result) {
        RelayOutcome superseded = new RelayOutcome.Superseded(
                report.incidentId(), report.correlationId(), sent.attempt(), result);
        MaintenanceRelay settled = current.relay().settle(sent, result, clock.instant(), policy);
        if (settled.equals(current.relay())) {
            return Optional.of(superseded);
        }
        return queue.save(current.withRelay(settled), current.version()) instanceof RelayQueue.SaveResult.Saved
                ? Optional.of(outcomeOf(report, settled, superseded))
                : Optional.empty();
    }

    private static RelayOutcome notRecorded(IncidentReport report, Sending sent, DeliveryResult result) {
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
