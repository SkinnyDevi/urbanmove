package com.urbanmove.incidents.architecture.usecases.incident;

import com.urbanmove.incidents.architecture.model.access.Permission;
import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.access.caller.HumanCaller;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.IncidentReport;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.vehicle.ReportedVehicle;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import com.urbanmove.incidents.architecture.ports.out.availability.VehicleCatalog;
import com.urbanmove.incidents.architecture.ports.out.availability.VehicleCatalog.VehicleLookup;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentWriter;
import com.urbanmove.incidents.architecture.usecases.IdempotencyCheck;
import com.urbanmove.incidents.architecture.usecases.IdempotencyCheck.Verdict;
import com.urbanmove.incidents.architecture.usecases.IdempotentRequest;
import com.urbanmove.incidents.architecture.usecases.OptimisticWrites;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/** Caso de uso: comprobar el vehículo en `availability` y guardar la incidencia con su relé pendiente. */
public final class ReportIncidentUseCase implements ReportIncident {

    private final IdempotencyCheck idempotency;
    private final IncidentWriter writer;
    private final VehicleCatalog vehicles;
    private final Clock clock;
    private final Supplier<IncidentId> incidentIds;

    public ReportIncidentUseCase(
            IdempotencyStore idempotencyStore,
            IncidentReader reader,
            IncidentWriter writer,
            VehicleCatalog vehicles,
            Clock clock,
            Supplier<IncidentId> incidentIds) {
        this.idempotency = new IdempotencyCheck(
                Objects.requireNonNull(idempotencyStore, "idempotencyStore"),
                Objects.requireNonNull(reader, "reader"));
        this.writer = Objects.requireNonNull(writer, "writer");
        this.vehicles = Objects.requireNonNull(vehicles, "vehicles");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.incidentIds = Objects.requireNonNull(incidentIds, "incidentIds");
    }

    @Override
    public Outcome execute(Command command) {
        if (!(command.caller() instanceof HumanCaller human) || !human.can(Permission.REPORT)) {
            return new Outcome.Forbidden();
        }
        IdempotentRequest request = requestOf(human.userId(), command);
        return replayOf(request).orElseGet(() -> reportNew(human.userId(), command, request));
    }

    private Outcome reportNew(UserId userId, Command command, IdempotentRequest request) {
        return switch (vehicles.find(command.vehicleId())) {
            case VehicleLookup.NotFound ignored -> new Outcome.VehicleNotFound(command.vehicleId());
            case VehicleLookup.Unavailable ignored -> new Outcome.AvailabilityUnavailable();
            case VehicleLookup.Found(var type, var zoneId) -> store(
                    openIncident(userId, command, new ReportedVehicle(command.vehicleId(), type, zoneId)), request);
        };
    }

    private Open openIncident(UserId userId, Command command, ReportedVehicle vehicle) {
        return Open.from(new IncidentReport(
                incidentIds.get(),
                vehicle,
                userId,
                command.type(),
                command.description(),
                command.location(),
                clock.instant(),
                command.correlationId()));
    }

    private Outcome store(Open incident, IdempotentRequest request) {
        return OptimisticWrites.retry(() -> create(incident, request), Outcome.ConcurrentConflict::new);
    }

    /** Vacío si no se guardó y la petición tampoco está aplicada: se reintenta. */
    private Optional<Outcome> create(Open incident, IdempotentRequest request) {
        if (writer.create(incident, request.recordFor(incident.report().incidentId()))
                instanceof IncidentWriter.Saved) {
            return Optional.of(new Outcome.Reported(incident));
        }
        return replayOf(request);
    }

    private Optional<Outcome> replayOf(IdempotentRequest request) {
        return switch (idempotency.verdictOn(request)) {
            case Verdict.New ignored -> Optional.empty();
            case Verdict.Repeated(var incident) -> Optional.of(new Outcome.Replayed(incident));
            case Verdict.KeyReused ignored -> Optional.of(new Outcome.IdempotencyKeyReused());
        };
    }

    private static IdempotentRequest requestOf(UserId userId, Command command) {
        return IdempotentRequest.of(
                command.idempotencyKey(),
                "REPORT",
                userId.value(),
                command.vehicleId().value(),
                command.type().name(),
                command.description().value(),
                command.location().map(location -> location.lat() + "," + location.lon()).orElse(""));
    }
}
