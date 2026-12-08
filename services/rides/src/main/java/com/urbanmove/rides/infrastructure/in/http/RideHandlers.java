package com.urbanmove.rides.infrastructure.in.http;

import com.urbanmove.rides.architecture.model.access.Caller;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.ports.in.ride.FinishRide;
import com.urbanmove.rides.architecture.ports.in.ride.GetRide;
import com.urbanmove.rides.architecture.ports.in.ride.ListRides;
import com.urbanmove.rides.architecture.ports.in.ride.StartRide;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Controladores HTTP del servicio `rides`: deserializan, invocan el caso de uso y traducen a HTTP/RFC 7807. */
public final class RideHandlers {

    private final RequestParser parser;
    private final StartRide startRide;
    private final FinishRide finishRide;
    private final GetRide getRide;
    private final ListRides listRides;

    public RideHandlers(
            RequestParser parser,
            StartRide startRide,
            FinishRide finishRide,
            GetRide getRide,
            ListRides listRides) {
        this.parser = Objects.requireNonNull(parser, "parser");
        this.startRide = Objects.requireNonNull(startRide, "startRide");
        this.finishRide = Objects.requireNonNull(finishRide, "finishRide");
        this.getRide = Objects.requireNonNull(getRide, "getRide");
        this.listRides = Objects.requireNonNull(listRides, "listRides");
    }

    public void start(Context ctx) {
        Caller caller = RidesHttpApi.caller(ctx);
        if (!(caller instanceof Caller.Human human)) {
            throw ApiProblem.forbidden();
        }
        RequestParser.ParsedStartRide parsed =
                parser.parseStartRide(ctx.body(), ctx.header("Idempotency-Key"));
        UUID correlationId = UUID.fromString(RidesHttpApi.correlationId(ctx));

        StartRide.Outcome outcome = startRide.execute(new StartRide.Command(
                human, parsed.vehicleId(), parsed.reservationId(), parsed.idempotencyKey(), correlationId));

        switch (outcome) {
            case StartRide.Outcome.Started(var ride) -> ctx.status(HttpStatus.CREATED)
                    .header("Location", "/rides/" + ride.rideId().value())
                    .json(RideResponse.from(ride));
            case StartRide.Outcome.AlreadyStarted(var ride) ->
                    ctx.status(HttpStatus.OK).json(RideResponse.from(ride));
            case StartRide.Outcome.IdempotencyKeyReused ignored -> throw ApiProblem.idempotencyKeyReused();
            case StartRide.Outcome.ReservationNotFound(var resId) ->
                    throw ApiProblem.notFound("Reservation " + resId.value() + " not found.");
            case StartRide.Outcome.ReservationForbidden(var resId) ->
                    throw ApiProblem.forbidden("Reservation " + resId.value() + " belongs to another user.");
            case StartRide.Outcome.ReservationNotActive(var resId, var state) ->
                    throw ApiProblem.invalidStateTransition(
                            state,
                            "START_RIDE",
                            "Reservation " + resId.value() + " cannot start a ride from state " + state);
            case StartRide.Outcome.ReservationVehicleMismatch(var resId, var expectedVehicleId) ->
                    throw ApiProblem.validation(
                            "reservationId",
                            "Reservation " + resId.value() + " does not belong to vehicle "
                                    + expectedVehicleId.value());
            case StartRide.Outcome.VehicleNotFound(var vehicleId) ->
                    throw ApiProblem.notFound("Vehicle " + vehicleId.value() + " not found.");
            case StartRide.Outcome.VehicleNotAvailable(var vehicleId, var currentState) ->
                    throw ApiProblem.vehicleNotAvailable(vehicleId, currentState);
            case StartRide.Outcome.ActiveRideExists(var userId, var existingRideId) ->
                    throw ApiProblem.activeRideExists(userId, existingRideId);
            case StartRide.Outcome.ConcurrentConflict ignored ->
                    throw ApiProblem.concurrentUpdate("Concurrent update while starting ride; retry.");
            case StartRide.Outcome.DependencyUnavailable(var service) ->
                    throw ApiProblem.dependencyUnavailable(service);
        }
    }

    public void finish(Context ctx) {
        Caller caller = RidesHttpApi.caller(ctx);
        RequestParser.ParsedFinishRide parsed = parser.parseFinishRide(
                ctx.pathParam("rideId"), ctx.body(), ctx.header("Idempotency-Key"));
        UUID correlationId = UUID.fromString(RidesHttpApi.correlationId(ctx));

        FinishRide.Outcome outcome = finishRide.execute(new FinishRide.Command(
                caller,
                parsed.rideId(),
                parsed.destinationZoneId(),
                parsed.distanceKm(),
                parsed.idempotencyKey(),
                correlationId));

        switch (outcome) {
            case FinishRide.Outcome.Finished(var ride) ->
                    ctx.status(HttpStatus.OK).json(RideResponse.from(ride));
            case FinishRide.Outcome.AlreadyFinished(var ride) ->
                    ctx.status(HttpStatus.OK).json(RideResponse.from(ride));
            case FinishRide.Outcome.NotFound(var rideId) ->
                    throw ApiProblem.notFound("Ride " + rideId.value() + " not found.");
            case FinishRide.Outcome.Forbidden ignored ->
                    throw ApiProblem.forbidden("You are not allowed to finish this ride.");
            case FinishRide.Outcome.InvalidDestinationZone(var zoneId) ->
                    throw ApiProblem.validation("destinationZoneId", "Unknown zone: " + zoneId.value());
            case FinishRide.Outcome.InvalidStateTransition(var currentState) ->
                    throw ApiProblem.invalidStateTransition(
                            currentState, "FINISH", "Ride cannot be finished from state " + currentState);
            case FinishRide.Outcome.IdempotencyKeyReused ignored -> throw ApiProblem.idempotencyKeyReused();
            case FinishRide.Outcome.ConcurrentConflict ignored ->
                    throw ApiProblem.concurrentUpdate("Concurrent update while finishing ride; retry.");
            case FinishRide.Outcome.DependencyUnavailable(var service) ->
                    throw ApiProblem.dependencyUnavailable(service);
        }
    }

    public void getById(Context ctx) {
        Caller caller = RidesHttpApi.caller(ctx);
        RideId rideId = parser.parseRideId(ctx.pathParam("rideId"));

        switch (getRide.execute(new GetRide.Query(caller, rideId))) {
            case GetRide.Outcome.Found(var ride) ->
                    ctx.status(HttpStatus.OK).json(RideResponse.from(ride));
            case GetRide.Outcome.NotFound(var id) ->
                    throw ApiProblem.notFound("Ride " + id.value() + " not found.");
            case GetRide.Outcome.Forbidden ignored ->
                    throw ApiProblem.forbidden("You are not allowed to view this ride.");
        }
    }

    public void list(Context ctx) {
        Caller caller = RidesHttpApi.caller(ctx);
        RequestParser.ParsedListQuery query = parser.parseListQuery(
                ctx.queryParam("status"),
                ctx.queryParam("userId"),
                ctx.queryParam("vehicleId"),
                ctx.queryParam("originZoneId"),
                ctx.queryParam("destinationZoneId"),
                ctx.queryParam("limit"),
                ctx.queryParam("cursor"));

        ListRides.Outcome outcome = listRides.execute(new ListRides.Query(
                caller,
                query.statuses(),
                query.userId(),
                query.vehicleId(),
                query.originZoneId(),
                query.destinationZoneId(),
                query.limit(),
                query.cursor()));

        switch (outcome) {
            case ListRides.Outcome.Listed(var page) -> {
                List<Map<String, Object>> items = page.items().stream().map(RideResponse::from).toList();
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("items", items);
                body.put("nextCursor", page.nextCursor().orElse(null));
                ctx.status(HttpStatus.OK).json(body);
            }
            case ListRides.Outcome.Forbidden ignored ->
                    throw ApiProblem.forbidden("You are only allowed to list your own rides.");
            case ListRides.Outcome.InvalidCursor ignored ->
                    throw ApiProblem.validation("cursor", "invalid pagination cursor");
        }
    }
}
