package com.urbanmove.incidents.architecture.usecases.relay;

import com.urbanmove.incidents.architecture.model.incident.RelayClaim;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.IncidentReport;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.RetryPolicy;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayPendingIncidents;
import com.urbanmove.incidents.architecture.ports.in.relay.UnexpectedRelayException;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceOrders;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue;
import java.time.Clock;
import java.util.Objects;
import java.util.function.Consumer;

/** Caso de uso: reclamar cada relé vencido, enviarlo a `maintenance` y guardar el resultado. */
public final class RelayPendingIncidentsUseCase implements RelayPendingIncidents {

    private final RelayQueue queue;
    private final OrderRequester requester;
    private final DeliveryRecorder recorder;
    private final RetryPolicy policy;
    private final Clock clock;

    public RelayPendingIncidentsUseCase(
            RelayQueue queue, IncidentReader reader, MaintenanceOrders orders, RetryPolicy policy, Clock clock) {
        this.queue = Objects.requireNonNull(queue, "queue");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.requester = new OrderRequester(Objects.requireNonNull(orders, "orders"));
        this.recorder = new DeliveryRecorder(Objects.requireNonNull(reader, "reader"), queue, policy, clock);
    }

    @Override
    public void execute(int limit, Consumer<RelayOutcome> onOutcome) {
        for (Incident due : queue.findDue(clock.instant(), limit)) {
            onOutcome.accept(relayIdentifyingFailures(due));
        }
    }

    private RelayOutcome relayIdentifyingFailures(Incident due) {
        try {
            return relay(due);
        } catch (RuntimeException | Error unexpected) {
            throw new UnexpectedRelayException(
                    due.report().incidentId(), due.report().correlationId(), unexpected);
        }
    }

    private RelayOutcome relay(Incident due) {
        IncidentReport report = due.report();
        RelayOutcome skipped = new RelayOutcome.Skipped(report.incidentId(), report.correlationId());
        return switch (due.claimRelay(clock.instant(), policy)) {
            case RelayClaim.NotClaimable ignored -> skipped;
            case RelayClaim.Exhausted(var exhausted, var failed) -> isSaved(exhausted, due)
                    ? new RelayOutcome.Failed(
                            report.incidentId(), report.correlationId(), failed.attempts(), failed.error())
                    : skipped;
            case RelayClaim.Claimed(var claimed, var sending, var request) -> isSaved(claimed, due)
                    ? recorder.save(report, sending, requester.send(request, report.correlationId()))
                    : skipped;
        };
    }

    private boolean isSaved(Incident claimed, Incident due) {
        return queue.save(claimed, due.version()) instanceof RelayQueue.SaveResult.Saved;
    }
}
