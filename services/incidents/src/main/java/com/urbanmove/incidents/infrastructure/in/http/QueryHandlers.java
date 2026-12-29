package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.ports.in.incident.GetIncident;
import com.urbanmove.incidents.architecture.ports.in.incident.ListIncidents;
import java.util.List;
import java.util.Objects;

/** `GET /incidents` y `GET /incidents/{incidentId}`. */
final class QueryHandlers {

    private final GetIncident getIncident;
    private final ListIncidents listIncidents;

    QueryHandlers(GetIncident getIncident, ListIncidents listIncidents) {
        this.getIncident = Objects.requireNonNull(getIncident, "getIncident");
        this.listIncidents = Objects.requireNonNull(listIncidents, "listIncidents");
    }

    Answer get(ApiRequest request) {
        return switch (request.incidentId()) {
            case Parsed.Valid<IncidentId>(var incidentId) ->
                    answerTo(getIncident.execute(new GetIncident.Query(request.caller(), incidentId)));
            case Parsed.Invalid<IncidentId>(var errors) -> Problem.validation(errors);
        };
    }

    Answer list(ApiRequest request) {
        QueryParameters query = request.query();
        Parsed<QueryParameters> known = query.onlyWith(
                "status", "type", "vehicleId", "zoneId", "userId", "technicianId", "limit", PageQuery.CURSOR);
        Parsed<FilterQuery> filter = FilterQuery.parse(query);
        Parsed<PageQuery> page = PageQuery.parse(query);
        if (known instanceof Parsed.Valid<QueryParameters>
                && filter instanceof Parsed.Valid<FilterQuery>(var validFilter)
                && page instanceof Parsed.Valid<PageQuery>(var validPage)) {
            return answerTo(listIncidents.execute(
                    new ListIncidents.Query(request.caller(), validFilter.filter(), validPage.page())));
        }
        return Problem.validation(Parsed.errorsOf(known, filter, page));
    }

    private static Answer answerTo(GetIncident.Outcome outcome) {
        return switch (outcome) {
            case GetIncident.Outcome.Found(var incident) -> Answer.Resource.ok(new IncidentBody(incident).toJson());
            case GetIncident.Outcome.NotFound(var incidentId) -> Problem.incidentNotFound(incidentId);
            case GetIncident.Outcome.Forbidden ignored -> Problem.forbidden();
        };
    }

    private static Answer answerTo(ListIncidents.Outcome outcome) {
        return switch (outcome) {
            case ListIncidents.Outcome.Listed(var page) -> Answer.Resource.ok(new IncidentPageBody(page).toJson());
            case ListIncidents.Outcome.Forbidden ignored -> Problem.forbidden();
            case ListIncidents.Outcome.InvalidCursor ignored -> Problem.validation(List.of(
                    new FieldError(PageQuery.CURSOR, "must be the nextCursor of a previous page")));
        };
    }
}
