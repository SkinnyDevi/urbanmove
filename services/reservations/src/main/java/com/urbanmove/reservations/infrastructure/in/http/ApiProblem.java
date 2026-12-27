package com.urbanmove.reservations.infrastructure.in.http;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleState;
import io.javalin.http.HttpStatus;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Error HTTP estructurado conforme a RFC 7807 (Problem Details). */
public final class ApiProblem extends RuntimeException {

    /** Error puntual sobre un campo o cabecera de entrada en respuestas 400 /problems/validation. */
    public record FieldError(String field, String message) {
    }

    private final HttpStatus status;
    private final String type;
    private final String title;
    private final Map<String, Object> extensions;

    public ApiProblem(
            HttpStatus status,
            String type,
            String title,
            String detail,
            Map<String, Object> extensions) {
        super(detail);
        this.status = Objects.requireNonNull(status, "status");
        this.type = Objects.requireNonNull(type, "type");
        this.title = Objects.requireNonNull(title, "title");
        this.extensions = extensions == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(extensions));
    }

    public ApiProblem(HttpStatus status, String type, String detail) {
        this(status, type, status.getMessage(), detail, Map.of());
    }

    public static ApiProblem unauthorized() {
        return unauthorized("Missing or invalid JWT.");
    }

    public static ApiProblem unauthorized(String detail) {
        return new ApiProblem(HttpStatus.UNAUTHORIZED, "/problems/unauthorized", detail);
    }

    public static ApiProblem forbidden() {
        return forbidden("Your role is not allowed to perform this operation.");
    }

    public static ApiProblem forbidden(String detail) {
        return new ApiProblem(HttpStatus.FORBIDDEN, "/problems/forbidden", detail);
    }

    public static ApiProblem notFound(String detail) {
        return new ApiProblem(HttpStatus.NOT_FOUND, "/problems/not-found", "Not found", detail, Map.of());
    }

    public static ApiProblem validation(List<FieldError> errors) {
        return new ApiProblem(
                HttpStatus.BAD_REQUEST,
                "/problems/validation",
                "Validation error",
                "Request validation failed.",
                Map.of("errors", List.copyOf(errors)));
    }

    public static ApiProblem validation(String field, String message) {
        return validation(List.of(new FieldError(field, message)));
    }

    public static ApiProblem conflict(String type, String title, String detail) {
        return new ApiProblem(HttpStatus.CONFLICT, type, title, detail, Map.of());
    }

    public static ApiProblem concurrentUpdate(String detail) {
        return new ApiProblem(
                HttpStatus.CONFLICT,
                "/problems/concurrent-update",
                "Concurrent update",
                detail,
                Map.of());
    }

    public static ApiProblem invalidStateTransition(String currentState, String action, String detail) {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("currentState", currentState);
        extra.put("action", action);
        return new ApiProblem(
                HttpStatus.CONFLICT,
                "/problems/invalid-state-transition",
                "Invalid state transition",
                detail,
                extra);
    }

    public static ApiProblem vehicleNotAvailable(
            VehicleId vehicleId, Optional<VehicleState> currentState) {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("vehicleId", vehicleId.value());
        currentState.ifPresent(state -> extra.put("currentState", state.name()));
        String detail = currentState
                .map(state -> "Vehicle " + vehicleId.value()
                        + " is currently " + state.name() + " and cannot be reserved.")
                .orElse("Vehicle " + vehicleId.value() + " is not available for reservation.");
        return new ApiProblem(
                HttpStatus.CONFLICT,
                "/problems/vehicle-not-available",
                "Vehicle not available",
                detail,
                extra);
    }

    public static ApiProblem activeReservationExists(
            UserId userId, Optional<ReservationId> existingReservationId) {
        Map<String, Object> extra = new LinkedHashMap<>();
        existingReservationId.ifPresent(id -> extra.put("existingReservationId", id.value()));
        return new ApiProblem(
                HttpStatus.CONFLICT,
                "/problems/active-reservation-exists",
                "Active reservation already exists",
                "User " + userId.value() + " already holds an active reservation.",
                extra);
    }

    public static ApiProblem idempotencyKeyReused() {
        return new ApiProblem(
                HttpStatus.CONFLICT,
                "/problems/idempotency-key-reused",
                "Idempotency key reused",
                "Idempotency-Key was already used for a different request.",
                Map.of());
    }

    public static ApiProblem dependencyUnavailable(String detail) {
        return new ApiProblem(
                HttpStatus.SERVICE_UNAVAILABLE,
                "/problems/dependency-unavailable",
                "Dependency unavailable",
                detail,
                Map.of());
    }

    public HttpStatus status() {
        return status;
    }

    public String type() {
        return type;
    }

    public String title() {
        return title;
    }

    public Map<String, Object> extensions() {
        return extensions;
    }
}
