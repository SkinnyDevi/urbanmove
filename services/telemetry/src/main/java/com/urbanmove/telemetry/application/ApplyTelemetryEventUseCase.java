package com.urbanmove.telemetry.application;

import com.urbanmove.telemetry.application.port.ProcessedEvents;
import com.urbanmove.telemetry.application.port.TelemetryEventWriter;
import com.urbanmove.telemetry.application.port.TelemetryReader;
import com.urbanmove.telemetry.application.port.VehicleChange;
import com.urbanmove.telemetry.domain.VehicleId;
import com.urbanmove.telemetry.domain.VehicleTelemetry;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Caso de uso: aplicar un evento del bus a la telemetría (consumidor idempotente). */
public final class ApplyTelemetryEventUseCase {
    private static final Logger log = LoggerFactory.getLogger(ApplyTelemetryEventUseCase.class);

    private final TelemetryReader reader;
    private final TelemetryEventWriter writer;
    private final ProcessedEvents processed;

    public ApplyTelemetryEventUseCase(TelemetryReader reader, TelemetryEventWriter writer, ProcessedEvents processed) {
        this.reader = Objects.requireNonNull(reader);
        this.writer = Objects.requireNonNull(writer);
        this.processed = Objects.requireNonNull(processed);
    }

    public EventOutcome execute(IncomingEvent incoming) {
        EventMetadata meta = incoming.metadata();
        if (processed.isProcessed(meta.eventId())) {
            return duplicate(meta);
        }
        List<VehicleChange> changes = changesFor(incoming.event(), meta);
        try {
            if (changes.isEmpty()) {
                writer.markProcessed(meta, EventOutcome.APPLIED);
            } else {
                writer.apply(changes, meta);
            }
        } catch (DuplicateEventException e) {
            return duplicate(meta);
        }
        log.atInfo().addKeyValue("eventId", meta.eventId().toString()).addKeyValue("eventType", meta.eventType())
                .addKeyValue("vehicles", changes.size()).log("Telemetry updated");
        return EventOutcome.APPLIED;
    }

    private List<VehicleChange> changesFor(TelemetryEvent event, EventMetadata meta) {
        return switch (event) {
            case TelemetryEvent.Purchased p -> reader.findById(p.vehicleId()).isPresent()
                    ? List.of()
                    : List.of(VehicleChange.created(VehicleTelemetry.register(p.vehicleId(), p.vehicleType(),
                            p.initialZone())));
            case TelemetryEvent.RideFinished r -> update(r.vehicleIds(), v -> v.finishRide(r.destination()));
            case TelemetryEvent.Relocated r -> update(r.vehicleIds(), v -> v.relocateTo(r.targetZone()));
            case TelemetryEvent.ReturnedToService r -> update(r.vehicleIds(), v -> v.returnToService(r.zone(),
                    meta.occurredAt()));
        };
    }

    private List<VehicleChange> update(List<VehicleId> ids, Consumer<VehicleTelemetry> action) {
        List<VehicleChange> changes = new ArrayList<>();
        for (VehicleId id : ids) {
            VehicleTelemetry vehicle = reader.findById(id).orElseThrow(() -> new UnknownVehicleException(id));
            VehicleChange change = VehicleChange.updated(vehicle);
            action.accept(vehicle);
            changes.add(change);
        }
        return changes;
    }

    private static EventOutcome duplicate(EventMetadata meta) {
        log.atInfo().addKeyValue("eventId", meta.eventId().toString()).addKeyValue("eventType", meta.eventType())
                .log("Duplicate event ignored");
        return EventOutcome.DUPLICATE;
    }
}
