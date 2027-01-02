package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.ports.in.incident.GetIncident;
import com.urbanmove.incidents.architecture.ports.in.incident.ListIncidents;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import com.urbanmove.incidents.infrastructure.in.http.RequestParser.ReportBody;
import com.urbanmove.incidents.infrastructure.in.http.answer.Answer;
import com.urbanmove.incidents.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.incidents.infrastructure.in.http.answer.Resource;
import com.urbanmove.incidents.infrastructure.in.http.parsing.Parsed;
import com.urbanmove.incidents.infrastructure.in.http.parsing.Parsed.FieldError;
import com.urbanmove.incidents.infrastructure.in.http.parsing.ParsedErrors;
import com.urbanmove.incidents.infrastructure.in.http.parsing.ParsedValue;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** `POST /incidents`, `GET /incidents` y `GET /incidents/{incidentId}`. */
final class IncidentHandlers {

    private static final Logger log = LoggerFactory.getLogger(IncidentHandlers.class);
    private static final String RETRY_WITH_THE_SAME_KEY = "; retry with the same Idempotency-Key.";
    private static final String SECONDS_TO_RETRY = "1";

    private final ReportIncident reportIncident;
    private final GetIncident getIncident;
    private final ListIncidents listIncidents;

    IncidentHandlers(ReportIncident reportIncident, GetIncident getIncident, ListIncidents listIncidents) {
        this.reportIncident = Objects.requireNonNull(reportIncident, "reportIncident");
        this.getIncident = Objects.requireNonNull(getIncident, "getIncident");
        this.listIncidents = Objects.requireNonNull(listIncidents, "listIncidents");
    }

    Answer report(RequestParser request) {
        Parsed<UUID> idempotencyKey = request.idempotencyKey();
        Parsed<ReportBody> body = request.body().then(ReportBody::parse);
        if (idempotencyKey instanceof ParsedValue<UUID>(var key)
                && body instanceof ParsedValue<ReportBody>(var report)) {
            return answerTo(reportIncident.execute(commandOf(request, key, report)));
        }
        return ApiProblem.validation(Parsed.errorsOf(idempotencyKey, body));
    }

    Answer get(RequestParser request) {
        return switch (request.incidentId()) {
            case ParsedValue<IncidentId>(var incidentId) ->
                    answerTo(getIncident.execute(new GetIncident.Query(request.caller(), incidentId)));
            case ParsedErrors<IncidentId>(var errors) -> ApiProblem.validation(errors);
        };
    }

    Answer list(RequestParser request) {
        QueryParser query = request.query();
        Parsed<QueryParser> known = query.onlyWith(
                "status", "type", "vehicleId", "zoneId", "userId", "technicianId", "limit", QueryParser.CURSOR);
        Parsed<IncidentFilter> filter = query.filter();
        Parsed<PageRequest> page = query.page();
        if (known instanceof ParsedValue<QueryParser>
                && filter instanceof ParsedValue<IncidentFilter>(var validFilter)
                && page instanceof ParsedValue<PageRequest>(var validPage)) {
            return answerTo(listIncidents.execute(new ListIncidents.Query(request.caller(), validFilter, validPage)));
        }
        return ApiProblem.validation(Parsed.errorsOf(known, filter, page));
    }

    private static ReportIncident.Command commandOf(RequestParser request, UUID key, ReportBody report) {
        return new ReportIncident.Command(
                request.caller(), report.vehicleId(), report.type(), report.description(), report.location(), key,
                request.correlationId());
    }

    private static Answer answerTo(ReportIncident.Outcome outcome) {
        return switch (outcome) {
            case ReportIncident.Outcome.Reported(var incident) -> created(incident);
            case ReportIncident.Outcome.Replayed(var incident) ->
                    Resource.ok(new IncidentResponse(incident).toJson());
            case ReportIncident.Outcome.Forbidden ignored -> ApiProblem.forbidden();
            case ReportIncident.Outcome.IdempotencyKeyReused ignored -> ApiProblem.idempotencyKeyReused(
                    "Idempotency-Key was already used for a different operation or payload.");
            case ReportIncident.Outcome.VehicleNotFound(var vehicleId) ->
                    ApiProblem.notFound("Vehicle " + vehicleId.value() + " was not found in availability.");
            case ReportIncident.Outcome.AvailabilityUnavailable ignored -> ApiProblem.dependencyUnavailable(
                    "Dependency availability did not respond after retries" + RETRY_WITH_THE_SAME_KEY);
            case ReportIncident.Outcome.ConcurrentConflict ignored -> ApiProblem.dependencyUnavailable(
                            "The incident could not be stored because of concurrent writes" + RETRY_WITH_THE_SAME_KEY)
                    .withHeader("Retry-After", SECONDS_TO_RETRY);
        };
    }

    private static Answer answerTo(GetIncident.Outcome outcome) {
        return switch (outcome) {
            case GetIncident.Outcome.Found(var incident) -> Resource.ok(new IncidentResponse(incident).toJson());
            case GetIncident.Outcome.NotFound(var incidentId) -> ApiProblem.incidentNotFound(incidentId);
            case GetIncident.Outcome.Forbidden ignored -> ApiProblem.forbidden();
        };
    }

    private static Answer answerTo(ListIncidents.Outcome outcome) {
        return switch (outcome) {
            case ListIncidents.Outcome.Listed(var page) -> Resource.ok(IncidentResponse.pageToJson(page));
            case ListIncidents.Outcome.Forbidden ignored -> ApiProblem.forbidden();
            case ListIncidents.Outcome.InvalidCursor ignored -> ApiProblem.validation(List.of(
                    new FieldError(QueryParser.CURSOR, "must be the nextCursor of a previous page")));
        };
    }

    private static Answer created(Incident incident) {
        String incidentId = incident.report().incidentId().value();
        log.atInfo().addKeyValue("incidentId", incidentId).log("Incident reported");
        return Resource.created(new IncidentResponse(incident).toJson(), "/incidents/" + incidentId);
    }
}
