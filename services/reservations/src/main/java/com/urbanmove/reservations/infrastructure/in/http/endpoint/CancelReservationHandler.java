package com.urbanmove.reservations.infrastructure.in.http.endpoint;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.ports.in.reservation.CancelReservation;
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

/** `POST /reservations/{reservationId}/cancel`. */
public final class CancelReservationHandler implements Handler {

    private static final Logger log = LoggerFactory.getLogger(CancelReservationHandler.class);

    private final RequestParser parser;
    private final CancelReservation cancelReservation;

    public CancelReservationHandler(RequestParser parser, CancelReservation cancelReservation) {
        this.parser = Objects.requireNonNull(parser, "parser");
        this.cancelReservation = Objects.requireNonNull(cancelReservation, "cancelReservation");
    }

    @Override
    public void handle(Context ctx) {
        Caller caller = RequestAttributes.caller(ctx);
        UUID correlationId = UUID.fromString(RequestAttributes.correlationId(ctx));
        RequestParser.ParsedCancelReservation parsed = parser.parseCancelReservation(
                ctx.pathParam("reservationId"), ctx.body(), ctx.header("Idempotency-Key"));

        answer(ctx, parsed.reservationId(), cancelReservation.execute(new CancelReservation.Command(
                caller,
                parsed.reservationId(),
                parsed.reason(),
                parsed.idempotencyKey(),
                correlationId)));
    }

    private static void answer(Context ctx, ReservationId requested, CancelReservation.Result result) {
        switch (result) {
            case CancelReservation.Result.Cancelled(var reservation) -> answerCancelled(ctx, reservation);
            case CancelReservation.Result.Replayed(var reservation) -> answerReplayed(ctx, reservation);
            case CancelReservation.Result.NotFound _ ->
                    throw ApiProblem.notFound("Reservation " + requested.value() + " was not found.");
            case CancelReservation.Result.Forbidden _ -> throw ApiProblem.forbidden();
            case CancelReservation.Result.InvalidState(var current, var action, var reason) ->
                    throw ApiProblem.invalidStateTransition(
                            ReservationResponse.statusOf(current), action.name(), reason);
            case CancelReservation.Result.IdempotencyKeyReused _ ->
                    throw ApiProblem.idempotencyKeyReused();
            case CancelReservation.Result.ConcurrentConflict _ ->
                    throw ApiProblem.concurrentUpdate(
                            "Reservation was modified concurrently; re-read and retry.");
        }
    }

    private static void answerCancelled(Context ctx, Reservation reservation) {
        log.atInfo()
                .addKeyValue("reservationId", reservation.reservationId().value())
                .addKeyValue("vehicleId", reservation.vehicleId().value())
                .log("Reservation cancelled");
        ctx.status(HttpStatus.OK).json(ReservationResponse.from(reservation));
    }

    private static void answerReplayed(Context ctx, Reservation reservation) {
        log.atInfo()
                .addKeyValue("reservationId", reservation.reservationId().value())
                .log("Idempotent cancelReservation replayed");
        ctx.status(HttpStatus.OK).json(ReservationResponse.from(reservation));
    }
}
