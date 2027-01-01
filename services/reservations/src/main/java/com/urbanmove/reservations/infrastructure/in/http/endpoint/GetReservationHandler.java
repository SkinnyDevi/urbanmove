package com.urbanmove.reservations.infrastructure.in.http.endpoint;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.ports.in.reservation.GetReservation;
import com.urbanmove.reservations.infrastructure.in.http.access.RequestAttributes;
import com.urbanmove.reservations.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.reservations.infrastructure.in.http.answer.ReservationResponse;
import com.urbanmove.reservations.infrastructure.in.http.parsing.RequestParser;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpStatus;
import java.util.Objects;

/** `GET /reservations/{reservationId}`. */
public final class GetReservationHandler implements Handler {

    private final RequestParser parser;
    private final GetReservation getReservation;

    public GetReservationHandler(RequestParser parser, GetReservation getReservation) {
        this.parser = Objects.requireNonNull(parser, "parser");
        this.getReservation = Objects.requireNonNull(getReservation, "getReservation");
    }

    @Override
    public void handle(Context ctx) {
        Caller caller = RequestAttributes.caller(ctx);
        ReservationId reservationId = parser.parseReservationId(ctx.pathParam("reservationId"));

        switch (getReservation.execute(new GetReservation.Command(caller, reservationId))) {
            case GetReservation.Result.Found(var reservation) ->
                    ctx.status(HttpStatus.OK).json(ReservationResponse.from(reservation));
            case GetReservation.Result.NotFound _ ->
                    throw ApiProblem.notFound("Reservation " + reservationId.value() + " was not found.");
            case GetReservation.Result.Forbidden _ -> throw ApiProblem.forbidden();
        }
    }
}
