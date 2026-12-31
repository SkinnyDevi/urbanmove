package com.urbanmove.incidents.architecture.usecases.action;

import com.urbanmove.incidents.architecture.model.TransitionResult;
import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.access.caller.HumanCaller;
import com.urbanmove.incidents.architecture.model.incident.action.RejectAction;
import com.urbanmove.incidents.architecture.model.incident.action.ResolveAction;
import com.urbanmove.incidents.architecture.model.incident.action.RetryRelayAction;
import com.urbanmove.incidents.architecture.model.incident.action.StartAction;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.ActionRejection;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.out.Lookup;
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
import java.util.UUID;

/** Caso de uso: aplicar una acción, releyendo la incidencia si otra escritura se adelanta. */
public final class PerformIncidentActionUseCase implements PerformIncidentAction {

    private final IdempotencyCheck idempotency;
    private final IncidentReader reader;
    private final IncidentWriter writer;
    private final Clock clock;

    public PerformIncidentActionUseCase(
            IdempotencyStore idempotencyStore, IncidentReader reader, IncidentWriter writer, Clock clock) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.idempotency = new IdempotencyCheck(
                Objects.requireNonNull(idempotencyStore, "idempotencyStore"), reader);
        this.writer = Objects.requireNonNull(writer, "writer");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Outcome execute(Command command) {
        if (!(command.caller() instanceof HumanCaller human)
                || !human.can(command.action().requiredPermission())) {
            return new Outcome.Forbidden();
        }
        IdempotentRequest request = requestOf(human.userId(), command);
        return replayOf(request).orElseGet(() -> perform(human.userId(), command, request));
    }

    private Outcome perform(UserId userId, Command command, IdempotentRequest request) {
        return OptimisticWrites.retry(
                () -> attempt(userId, command, request), Outcome.ConcurrentConflict::new);
    }

    /** Vacío si otra escritura se adelantó y hay que releer. */
    private Optional<Outcome> attempt(UserId userId, Command command, IdempotentRequest request) {
        return switch (reader.findById(command.incidentId())) {
            case Lookup.Found<Incident>(var current) -> apply(current, userId, command, request);
            case Lookup.NotFound<Incident> ignored -> Optional.of(new Outcome.NotFound(command.incidentId()));
        };
    }

    private Optional<Outcome> apply(Incident current, UserId userId, Command command, IdempotentRequest request) {
        return switch (current.perform(command.action(), userId, clock.instant())) {
            case TransitionResult.Transitioned<Incident, ActionRejection>(var next) ->
                    store(next, current.version(), request);
            case TransitionResult.Rejected<Incident, ActionRejection>(var rejection) -> replayOf(request)
                    .or(() -> Optional.of(new Outcome.InvalidTransition(current, rejection)));
        };
    }

    private Optional<Outcome> store(Incident next, long expectedVersion, IdempotentRequest request) {
        if (writer.update(next, expectedVersion, request.recordFor(next.report().incidentId()))
                instanceof IncidentWriter.Saved) {
            return Optional.of(new Outcome.Applied(next));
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
        UUID key = command.idempotencyKey();
        String user = userId.value();
        String incident = command.incidentId().value();
        return switch (command.action()) {
            case StartAction ignored -> IdempotentRequest.of(key, "START", user, incident);
            case ResolveAction(var resolution) ->
                    IdempotentRequest.of(key, "RESOLVE", user, incident, resolution.value());
            case RejectAction(var reason) -> IdempotentRequest.of(key, "REJECT", user, incident, reason.value());
            case RetryRelayAction ignored -> IdempotentRequest.of(key, "RETRY_RELAY", user, incident);
        };
    }
}
