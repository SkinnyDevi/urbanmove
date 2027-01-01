package com.urbanmove.reservations.infrastructure.in.http.endpoint;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.ports.in.reservation.ListReservations;
import com.urbanmove.reservations.infrastructure.in.http.access.RequestAttributes;
import com.urbanmove.reservations.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.reservations.infrastructure.in.http.answer.ReservationPageResponse;
import com.urbanmove.reservations.infrastructure.in.http.parsing.QueryParser;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpStatus;
import java.util.Objects;

/** `GET /reservations`. */
public final class ListReservationsHandler implements Handler {

    private final ListReservations listReservations;

    public ListReservationsHandler(ListReservations listReservations) {
        this.listReservations = Objects.requireNonNull(listReservations, "listReservations");
    }

    @Override
    public void handle(Context ctx) {
        Caller caller = RequestAttributes.caller(ctx);
        QueryParser.ParsedListQuery query = QueryParser.parseListQuery(ctx::queryParam);

        switch (listReservations.execute(new ListReservations.Command(caller, query.filter(), query.page()))) {
            case ListReservations.Result.Listed(var page) ->
                    ctx.status(HttpStatus.OK).json(ReservationPageResponse.from(page));
            case ListReservations.Result.Forbidden _ -> throw ApiProblem.forbidden();
            case ListReservations.Result.InvalidCursor _ ->
                    throw ApiProblem.validation("cursor", "invalid pagination cursor");
        }
    }
}
