package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentAction;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.RejectionReason;
import com.urbanmove.incidents.architecture.model.incident.Resolution;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Acciones `POST /incidents/{incidentId}/...`. */
final class ActionHandlers {

    private static final Logger log = LoggerFactory.getLogger(ActionHandlers.class);

    private final PerformIncidentAction useCase;

    ActionHandlers(PerformIncidentAction useCase) {
        this.useCase = Objects.requireNonNull(useCase, "useCase");
    }

    Answer start(ApiRequest request) {
        return perform(request, new Parsed.Valid<>(new IncidentAction.Start()));
    }

    Answer resolve(ApiRequest request) {
        return perform(request, request.body()
                .then(body -> body.onlyText("resolution", Resolution::parse))
                .then(resolution -> new Parsed.Valid<>(new IncidentAction.Resolve(resolution))));
    }

    Answer reject(ApiRequest request) {
        return perform(request, request.body()
                .then(body -> body.onlyText("reason", RejectionReason::parse))
                .then(reason -> new Parsed.Valid<>(new IncidentAction.Reject(reason))));
    }

    Answer retryRelay(ApiRequest request) {
        return perform(request, new Parsed.Valid<>(new IncidentAction.RetryRelay()));
    }

    private Answer perform(ApiRequest request, Parsed<IncidentAction> requested) {
        Parsed<UUID> idempotencyKey = request.idempotencyKey();
        Parsed<IncidentId> incidentId = request.incidentId();
        if (idempotencyKey instanceof Parsed.Valid<UUID>(var key)
                && incidentId instanceof Parsed.Valid<IncidentId>(var id)
                && requested instanceof Parsed.Valid<IncidentAction>(var action)) {
            return perform(new PerformIncidentAction.Command(request.caller(), id, action, key));
        }
        return Problem.validation(Parsed.errorsOf(idempotencyKey, incidentId, requested));
    }

    private Answer perform(PerformIncidentAction.Command command) {
        return switch (useCase.execute(command)) {
            case PerformIncidentAction.Outcome.Applied(var incident) -> applied(incident, command.action());
            case PerformIncidentAction.Outcome.Replayed(var incident) ->
                    Answer.Resource.ok(new IncidentBody(incident).toJson());
            case PerformIncidentAction.Outcome.Forbidden ignored -> Problem.forbidden();
            case PerformIncidentAction.Outcome.NotFound(var incidentId) -> Problem.incidentNotFound(incidentId);
            case PerformIncidentAction.Outcome.InvalidTransition(var current, var rejection) ->
                    new IllegalAction(current, rejection).toProblem();
            case PerformIncidentAction.Outcome.IdempotencyKeyReused ignored ->
                    Problem.idempotencyKeyReused("Idempotency-Key was already used for a different operation.");
            case PerformIncidentAction.Outcome.ConcurrentConflict ignored ->
                    Problem.concurrentUpdate(command.incidentId());
        };
    }

    private static Answer applied(Incident incident, IncidentAction action) {
        log.atInfo()
                .addKeyValue("incidentId", incident.report().incidentId().value())
                .addKeyValue("action", ActionName.of(action))
                .log("Incident action applied");
        return Answer.Resource.ok(new IncidentBody(incident).toJson());
    }
}
