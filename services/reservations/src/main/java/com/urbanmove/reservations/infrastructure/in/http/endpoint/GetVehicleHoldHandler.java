package com.urbanmove.reservations.infrastructure.in.http.endpoint;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.ports.in.reservation.GetVehicleHold;
import com.urbanmove.reservations.infrastructure.in.http.access.RequestAttributes;
import com.urbanmove.reservations.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.reservations.infrastructure.in.http.answer.VehicleHoldResponse;
import com.urbanmove.reservations.infrastructure.in.http.parsing.RequestParser;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpStatus;
import java.util.Objects;

/** `GET /reservations/vehicles/{vehicleId}/hold`. */
public final class GetVehicleHoldHandler implements Handler {

    private final RequestParser parser;
    private final GetVehicleHold getVehicleHold;

    public GetVehicleHoldHandler(RequestParser parser, GetVehicleHold getVehicleHold) {
        this.parser = Objects.requireNonNull(parser, "parser");
        this.getVehicleHold = Objects.requireNonNull(getVehicleHold, "getVehicleHold");
    }

    @Override
    public void handle(Context ctx) {
        Caller caller = RequestAttributes.caller(ctx);
        VehicleId vehicleId = parser.parseVehicleId(ctx.pathParam("vehicleId"));

        switch (getVehicleHold.execute(new GetVehicleHold.Command(caller, vehicleId))) {
            case GetVehicleHold.Result.Found(var view) ->
                    ctx.status(HttpStatus.OK).json(VehicleHoldResponse.from(view));
            case GetVehicleHold.Result.Forbidden _ -> throw ApiProblem.forbidden();
        }
    }
}
