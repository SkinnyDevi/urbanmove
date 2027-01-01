package com.urbanmove.reservations.infrastructure.in.http.endpoint;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.ports.in.reservation.CreateReservation;
import com.urbanmove.reservations.infrastructure.in.http.access.RequestAttributes;
import com.urbanmove.reservations.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.reservations.infrastructure.in.http.answer.ReservationResponse;
import com.urbanmove.reservations.infrastructure.in.http.parsing.RequestParser;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpStatus;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** `POST /reservations`. */
public final class CreateReservationHandler implements Handler {

    private static final Logger log = LoggerFactory.getLogger(CreateReservationHandler.class);

    private final RequestParser parser;
    private final CreateReservation createReservation;

    public CreateReservationHandler(RequestParser parser, CreateReservation createReservation) {
        this.parser = Objects.requireNonNull(parser, "parser");
        this.createReservation = Objects.requireNonNull(createReservation, "createReservation");
    }

    @Override
    public void handle(Context ctx) {
        Caller caller = RequestAttributes.caller(ctx);
        UUID correlationId = UUID.fromString(RequestAttributes.correlationId(ctx));
        RequestParser.ParsedCreateReservation parsed =
                parser.parseCreateReservation(ctx.body(), ctx.header("Idempotency-Key"));

        answer(ctx, createReservation.execute(new CreateReservation.Command(
                caller, parsed.vehicleId(), parsed.idempotencyKey(), correlationId)));
    }

    private static void answer(Context ctx, CreateReservation.Result result) {
        switch (result) {
            case CreateReservation.Result.Created(var reservation) -> answerCreated(ctx, reservation);
            case CreateReservation.Result.Replayed(var reservation) -> answerReplayed(ctx, reservation);
            case CreateReservation.Result.Forbidden _ -> throw ApiProblem.forbidden();
            case CreateReservation.Result.VehicleNotFound(var vehicleId) ->
                    throw ApiProblem.notFound("Vehicle " + vehicleId.value() + " was not found.");
            case CreateReservation.Result.VehicleNotAvailable(var vehicleId, var currentState) ->
                    throw ApiProblem.vehicleNotAvailable(vehicleId, currentState);
            case CreateReservation.Result.ActiveReservationExists(var userId, var existingId) ->
                    throw ApiProblem.activeReservationExists(userId, existingId);
            case CreateReservation.Result.IdempotencyKeyReused _ ->
                    throw ApiProblem.idempotencyKeyReused();
            case CreateReservation.Result.ConcurrentConflict _ ->
                    throw ApiProblem.concurrentUpdate(
                            "A concurrent operation modified the resource; retry the request.");
            case CreateReservation.Result.DependencyUnavailable _ ->
                    throw ApiProblem.dependencyUnavailable(
                            "Availability service did not respond after retries; retry with the same Idempotency-Key.");
        }
    }

    private static void answerCreated(Context ctx, Reservation reservation) {
        log.atInfo()
                .addKeyValue("reservationId", reservation.reservationId().value())
                .addKeyValue("vehicleId", reservation.vehicleId().value())
                .addKeyValue("zoneId", reservation.zoneId().value())
                .log("Vehicle reserved successfully");
        ctx.status(HttpStatus.CREATED)
                .header("Location", "/reservations/" + reservation.reservationId().value())
                .json(ReservationResponse.from(reservation));
    }

    private static void answerReplayed(Context ctx, Reservation reservation) {
        log.atInfo()
                .addKeyValue("reservationId", reservation.reservationId().value())
                .log("Idempotent createReservation replayed");
        ctx.status(HttpStatus.OK).json(ReservationResponse.from(reservation));
    }
}
