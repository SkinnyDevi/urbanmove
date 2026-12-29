package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** `POST /incidents`. */
final class ReportHandler {

    private static final Logger log = LoggerFactory.getLogger(ReportHandler.class);
    private static final String RETRY_WITH_THE_SAME_KEY = "; retry with the same Idempotency-Key.";
    private static final String SECONDS_TO_RETRY = "1";

    private final ReportIncident useCase;

    ReportHandler(ReportIncident useCase) {
        this.useCase = Objects.requireNonNull(useCase, "useCase");
    }

    Answer report(ApiRequest request) {
        Parsed<UUID> idempotencyKey = request.idempotencyKey();
        Parsed<ReportBody> body = request.body().then(ReportBody::parse);
        if (idempotencyKey instanceof Parsed.Valid<UUID>(var key)
                && body instanceof Parsed.Valid<ReportBody>(var report)) {
            return answerTo(useCase.execute(commandOf(request, key, report)));
        }
        return Problem.validation(Parsed.errorsOf(idempotencyKey, body));
    }

    private static ReportIncident.Command commandOf(ApiRequest request, UUID key, ReportBody report) {
        return new ReportIncident.Command(
                request.caller(), report.vehicleId(), report.type(), report.description(), report.location(), key,
                request.correlationId());
    }

    private static Answer answerTo(ReportIncident.Outcome outcome) {
        return switch (outcome) {
            case ReportIncident.Outcome.Reported(var incident) -> created(incident);
            case ReportIncident.Outcome.Replayed(var incident) ->
                    Answer.Resource.ok(new IncidentBody(incident).toJson());
            case ReportIncident.Outcome.Forbidden ignored -> Problem.forbidden();
            case ReportIncident.Outcome.IdempotencyKeyReused ignored -> Problem.idempotencyKeyReused(
                    "Idempotency-Key was already used for a different operation or payload.");
            case ReportIncident.Outcome.VehicleNotFound(var vehicleId) ->
                    Problem.notFound("Vehicle " + vehicleId.value() + " was not found in availability.");
            case ReportIncident.Outcome.AvailabilityUnavailable ignored -> Problem.dependencyUnavailable(
                    "Dependency availability did not respond after retries" + RETRY_WITH_THE_SAME_KEY);
            case ReportIncident.Outcome.ConcurrentConflict ignored -> Problem.dependencyUnavailable(
                            "The incident could not be stored because of concurrent writes" + RETRY_WITH_THE_SAME_KEY)
                    .withHeader("Retry-After", SECONDS_TO_RETRY);
        };
    }

    private static Answer created(Incident incident) {
        String incidentId = incident.report().incidentId().value();
        log.atInfo().addKeyValue("incidentId", incidentId).log("Incident reported");
        return Answer.Resource.created(new IncidentBody(incident).toJson(), "/incidents/" + incidentId);
    }
}
