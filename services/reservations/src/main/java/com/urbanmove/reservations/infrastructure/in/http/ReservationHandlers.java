package com.urbanmove.reservations.infrastructure.in.http;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.reservation.PageRequest;
import com.urbanmove.reservations.architecture.model.reservation.ReservationFilter;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.ports.in.expiration.ExpireReservations;
import com.urbanmove.reservations.architecture.ports.in.reservation.CancelReservation;
import com.urbanmove.reservations.architecture.ports.in.reservation.CreateReservation;
import com.urbanmove.reservations.architecture.ports.in.reservation.GetReservation;
import com.urbanmove.reservations.architecture.ports.in.reservation.GetVehicleHold;
import com.urbanmove.reservations.architecture.ports.in.reservation.ListReservations;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Handlers HTTP delgados que traducen entre Javalin y los puertos de entrada de `reservations`. */
public final class ReservationHandlers {

    private static final Logger log = LoggerFactory.getLogger(ReservationHandlers.class);

    private final RequestParser parser;
    private final CreateReservation createReservation;
    private final GetReservation getReservation;
    private final ListReservations listReservations;
    private final CancelReservation cancelReservation;
    private final GetVehicleHold getVehicleHold;
    private final ExpireReservations expireReservations;

    public ReservationHandlers(
            RequestParser parser,
            CreateReservation createReservation,
            GetReservation getReservation,
            ListReservations listReservations,
            CancelReservation cancelReservation,
            GetVehicleHold getVehicleHold,
            ExpireReservations expireReservations) {
        this.parser = Objects.requireNonNull(parser, "parser");
        this.createReservation = Objects.requireNonNull(createReservation, "createReservation");
        this.getReservation = Objects.requireNonNull(getReservation, "getReservation");
        this.listReservations = Objects.requireNonNull(listReservations, "listReservations");
        this.cancelReservation = Objects.requireNonNull(cancelReservation, "cancelReservation");
        this.getVehicleHold = Objects.requireNonNull(getVehicleHold, "getVehicleHold");
        this.expireReservations = Objects.requireNonNull(expireReservations, "expireReservations");
    }

    public void create(Context ctx) {
        Caller caller = ReservationsHttpApi.caller(ctx);
        UUID correlationId = UUID.fromString(ReservationsHttpApi.correlationId(ctx));
        RequestParser.ParsedCreateReservation parsed =
                parser.parseCreateReservation(ctx.body(), ctx.header("Idempotency-Key"));

        switch (createReservation.execute(new CreateReservation.Command(
                caller, parsed.vehicleId(), parsed.idempotencyKey(), correlationId))) {
            case CreateReservation.Result.Created(var reservation) -> {
                log.atInfo()
                        .addKeyValue("reservationId", reservation.reservationId().value())
                        .addKeyValue("vehicleId", reservation.vehicleId().value())
                        .addKeyValue("zoneId", reservation.zoneId().value())
                        .log("Vehicle reserved successfully");
                ctx.status(HttpStatus.CREATED)
                        .header("Location", "/reservations/" + reservation.reservationId().value())
                        .json(ReservationResponse.from(reservation));
            }
            case CreateReservation.Result.Replayed(var reservation) -> {
                log.atInfo()
                        .addKeyValue("reservationId", reservation.reservationId().value())
                        .log("Idempotent createReservation replayed");
                ctx.status(HttpStatus.OK).json(ReservationResponse.from(reservation));
            }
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

    public void list(Context ctx) {
        Caller caller = ReservationsHttpApi.caller(ctx);
        RequestParser.ParsedListQuery parsed = parser.parseListQuery(
                ctx.queryParam("status"),
                ctx.queryParam("userId"),
                ctx.queryParam("vehicleId"),
                ctx.queryParam("zoneId"),
                ctx.queryParam("limit"),
                ctx.queryParam("cursor"));

        switch (listReservations.execute(new ListReservations.Command(
                caller,
                new ReservationFilter(parsed.statuses(), parsed.userId(), parsed.vehicleId(), parsed.zoneId()),
                new PageRequest(parsed.limit(), parsed.cursor())))) {
            case ListReservations.Result.Listed(var page) ->
                    ctx.status(HttpStatus.OK).json(ReservationResponse.PageResponse.from(page));
            case ListReservations.Result.Forbidden _ -> throw ApiProblem.forbidden();
            case ListReservations.Result.InvalidCursor _ ->
                    throw ApiProblem.validation("cursor", "invalid pagination cursor");
        }
    }

    public void getById(Context ctx) {
        Caller caller = ReservationsHttpApi.caller(ctx);
        ReservationId reservationId = parser.parseReservationId(ctx.pathParam("reservationId"));

        switch (getReservation.execute(new GetReservation.Command(caller, reservationId))) {
            case GetReservation.Result.Found(var reservation) ->
                    ctx.status(HttpStatus.OK).json(ReservationResponse.from(reservation));
            case GetReservation.Result.NotFound _ ->
                    throw ApiProblem.notFound("Reservation " + reservationId.value() + " was not found.");
            case GetReservation.Result.Forbidden _ -> throw ApiProblem.forbidden();
        }
    }

    public void cancel(Context ctx) {
        Caller caller = ReservationsHttpApi.caller(ctx);
        UUID correlationId = UUID.fromString(ReservationsHttpApi.correlationId(ctx));
        RequestParser.ParsedCancelReservation parsed = parser.parseCancelReservation(
                ctx.pathParam("reservationId"), ctx.body(), ctx.header("Idempotency-Key"));

        switch (cancelReservation.execute(new CancelReservation.Command(
                caller,
                parsed.reservationId(),
                parsed.reason(),
                parsed.idempotencyKey(),
                correlationId))) {
            case CancelReservation.Result.Cancelled(var reservation) -> {
                log.atInfo()
                        .addKeyValue("reservationId", reservation.reservationId().value())
                        .addKeyValue("vehicleId", reservation.vehicleId().value())
                        .log("Reservation cancelled");
                ctx.status(HttpStatus.OK).json(ReservationResponse.from(reservation));
            }
            case CancelReservation.Result.Replayed(var reservation) -> {
                log.atInfo()
                        .addKeyValue("reservationId", reservation.reservationId().value())
                        .log("Idempotent cancelReservation replayed");
                ctx.status(HttpStatus.OK).json(ReservationResponse.from(reservation));
            }
            case CancelReservation.Result.NotFound _ ->
                    throw ApiProblem.notFound("Reservation " + parsed.reservationId().value() + " was not found.");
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

    public void getVehicleHold(Context ctx) {
        Caller caller = ReservationsHttpApi.caller(ctx);
        VehicleId vehicleId = parser.parseVehicleId(ctx.pathParam("vehicleId"));

        switch (getVehicleHold.execute(new GetVehicleHold.Command(caller, vehicleId))) {
            case GetVehicleHold.Result.Found(var view) ->
                    ctx.status(HttpStatus.OK).json(VehicleHoldResponse.from(view));
            case GetVehicleHold.Result.Forbidden _ -> throw ApiProblem.forbidden();
        }
    }

    public void expire(Context ctx) {
        Caller caller = ReservationsHttpApi.caller(ctx);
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
