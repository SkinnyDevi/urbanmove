package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.RejectionReason;
import com.urbanmove.incidents.architecture.model.incident.Resolution;
import com.urbanmove.incidents.architecture.model.incident.action.IncidentAction;
import com.urbanmove.incidents.architecture.model.incident.action.RejectAction;
import com.urbanmove.incidents.architecture.model.incident.action.ResolveAction;
import com.urbanmove.incidents.architecture.model.incident.action.RetryRelayAction;
import com.urbanmove.incidents.architecture.model.incident.action.StartAction;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.ActionRejection;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.infrastructure.in.http.IncidentResponse.IncidentStatus;
import com.urbanmove.incidents.infrastructure.in.http.IncidentResponse.RelayStatus;
import com.urbanmove.incidents.infrastructure.in.http.answer.Answer;
import com.urbanmove.incidents.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.incidents.infrastructure.in.http.answer.Resource;
import com.urbanmove.incidents.infrastructure.in.http.parsing.Parsed;
import com.urbanmove.incidents.infrastructure.in.http.parsing.ParsedValue;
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

    Answer start(RequestParser request) {
        return perform(request, new ParsedValue<>(new StartAction()));
    }

    Answer resolve(RequestParser request) {
        return perform(request, request.body()
                .then(body -> body.onlyText("resolution", Resolution::parse))
                .then(resolution -> new ParsedValue<>(new ResolveAction(resolution))));
    }

    Answer reject(RequestParser request) {
        return perform(request, request.body()
                .then(body -> body.onlyText("reason", RejectionReason::parse))
                .then(reason -> new ParsedValue<>(new RejectAction(reason))));
    }

    Answer retryRelay(RequestParser request) {
        return perform(request, new ParsedValue<>(new RetryRelayAction()));
    }

    private Answer perform(RequestParser request, Parsed<IncidentAction> requested) {
        Parsed<UUID> idempotencyKey = request.idempotencyKey();
        Parsed<IncidentId> incidentId = request.incidentId();
        if (idempotencyKey instanceof ParsedValue<UUID>(var key)
                && incidentId instanceof ParsedValue<IncidentId>(var id)
                && requested instanceof ParsedValue<IncidentAction>(var action)) {
            return perform(new PerformIncidentAction.Command(request.caller(), id, action, key));
        }
        return ApiProblem.validation(Parsed.errorsOf(idempotencyKey, incidentId, requested));
    }

    private Answer perform(PerformIncidentAction.Command command) {
        return switch (useCase.execute(command)) {
            case PerformIncidentAction.Outcome.Applied(var incident) -> applied(incident, command.action());
            case PerformIncidentAction.Outcome.Replayed(var incident) ->
                    Resource.ok(new IncidentResponse(incident).toJson());
            case PerformIncidentAction.Outcome.Forbidden ignored -> ApiProblem.forbidden();
            case PerformIncidentAction.Outcome.NotFound(var incidentId) -> ApiProblem.incidentNotFound(incidentId);
            case PerformIncidentAction.Outcome.InvalidTransition(var current, var rejection) ->
                    new IllegalAction(current, rejection).toProblem();
            case PerformIncidentAction.Outcome.IdempotencyKeyReused ignored ->
                    ApiProblem.idempotencyKeyReused("Idempotency-Key was already used for a different operation.");
            case PerformIncidentAction.Outcome.ConcurrentConflict ignored ->
                    ApiProblem.concurrentUpdate(command.incidentId());
        };
    }

    private static Answer applied(Incident incident, IncidentAction action) {
        log.atInfo()
                .addKeyValue("incidentId", incident.report().incidentId().value())
                .addKeyValue("action", ActionName.of(action))
                .log("Incident action applied");
        return Resource.ok(new IncidentResponse(incident).toJson());
    }

    /** Acción sobre una incidencia tal como la publica el contrato. */
    enum ActionName {
        START,
        RESOLVE,
        REJECT,
        RETRY_RELAY;

        static ActionName of(IncidentAction action) {
            return switch (action) {
                case StartAction ignored -> START;
                case ResolveAction ignored -> RESOLVE;
                case RejectAction ignored -> REJECT;
                case RetryRelayAction ignored -> RETRY_RELAY;
            };
        }
    }

    /** Acción que el estado de la incidencia o el de su relé no admite. */
    private record IllegalAction(Incident current, ActionRejection rejection) {

        ApiProblem toProblem() {
            ActionName action = ActionName.of(rejection.action());
            String attempt = "Cannot perform action '" + action + "' on ";
            String incidentId = current.report().incidentId().value();
            return switch (rejection.cause()) {
                case INCIDENT_STATE -> {
                    String state = IncidentStatus.of(current).name();
                    yield ApiProblem.invalidTransition(
                            attempt + nounFor(action) + incidentId + " in state " + state + ".", state, action.name());
                }
                case RELAY_STATE -> {
                    String state = RelayStatus.of(current.relay()).name();
                    yield ApiProblem.invalidTransition(
                            attempt + "incident " + incidentId + " while maintenanceRelayStatus is " + state + ".",
                            state, action.name());
                }
            };
        }

        /** Para relanzar un relé, el único estado de la incidencia que lo impide es estar cerrada. */
        private static String nounFor(ActionName action) {
            return switch (action) {
                case START, RESOLVE, REJECT -> "incident ";
                case RETRY_RELAY -> "closed incident ";
            };
        }
    }
}
