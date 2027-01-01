package com.urbanmove.reservations.infrastructure.in.http.endpoint;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.ports.in.expiration.ExpireReservations;
import com.urbanmove.reservations.infrastructure.in.http.access.RequestAttributes;
import com.urbanmove.reservations.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.reservations.infrastructure.in.http.answer.ExpirationBatchResponse;
import com.urbanmove.reservations.infrastructure.in.http.parsing.RequestParser;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpStatus;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** `POST /reservations/expirations`, que invoca la Lambda `reservation-expiration`. */
public final class ExpireReservationsHandler implements Handler {

    private static final Logger log = LoggerFactory.getLogger(ExpireReservationsHandler.class);

    private final RequestParser parser;
    private final ExpireReservations expireReservations;

    public ExpireReservationsHandler(RequestParser parser, ExpireReservations expireReservations) {
        this.parser = Objects.requireNonNull(parser, "parser");
        this.expireReservations = Objects.requireNonNull(expireReservations, "expireReservations");
    }

    @Override
    public void handle(Context ctx) {
        Caller caller = RequestAttributes.caller(ctx);
        int maxBatchSize = parser.parseExpireReservations(ctx.body());

        switch (expireReservations.execute(new ExpireReservations.Command(caller, maxBatchSize))) {
            case ExpireReservations.Result.Completed(var summary) -> {
                log.atInfo()
                        .addKeyValue("expiredCount", summary.expiredCount())
                        .addKeyValue("hasMore", summary.hasMore())
                        .log("Expiration batch completed");
                ctx.status(HttpStatus.OK).json(ExpirationBatchResponse.from(summary));
            }
            case ExpireReservations.Result.Forbidden _ -> throw ApiProblem.forbidden();
        }
    }
}
