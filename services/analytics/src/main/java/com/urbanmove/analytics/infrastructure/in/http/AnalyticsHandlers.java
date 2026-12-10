package com.urbanmove.analytics.infrastructure.in.http;

import com.urbanmove.analytics.architecture.model.access.Caller;
import com.urbanmove.analytics.architecture.ports.in.demand.GetDemandDataMart;
import com.urbanmove.analytics.architecture.ports.in.fleet.GetFleetDataMart;
import com.urbanmove.analytics.architecture.ports.in.maintenance.GetMaintenanceDataMart;
import com.urbanmove.analytics.architecture.ports.in.operations.GetOperationsDataMart;
import com.urbanmove.analytics.architecture.ports.in.reservations.GetReservationsDataMart;
import com.urbanmove.analytics.architecture.ports.in.rides.GetRidesDataMart;
import com.urbanmove.analytics.architecture.ports.in.summary.GetAnalyticsSummary;
import com.urbanmove.analytics.architecture.ports.in.users.GetUsersDataMart;

import io.javalin.http.Context;
import io.javalin.http.HttpStatus;

import java.util.Objects;

/** Manejadores HTTP de los 8 endpoints analíticos de `services/analytics`. */
public final class AnalyticsHandlers {

    private final GetAnalyticsSummary getSummary;
    private final GetUsersDataMart getUsers;
    private final GetReservationsDataMart getReservations;
    private final GetRidesDataMart getRides;
    private final GetFleetDataMart getFleet;
    private final GetMaintenanceDataMart getMaintenance;
    private final GetOperationsDataMart getOperations;
    private final GetDemandDataMart getDemand;
    private final RequestParser parser;

    public AnalyticsHandlers(
            GetAnalyticsSummary getSummary,
            GetUsersDataMart getUsers,
            GetReservationsDataMart getReservations,
            GetRidesDataMart getRides,
            GetFleetDataMart getFleet,
            GetMaintenanceDataMart getMaintenance,
            GetOperationsDataMart getOperations,
            GetDemandDataMart getDemand,
            RequestParser parser) {
        this.getSummary = Objects.requireNonNull(getSummary, "getSummary");
        this.getUsers = Objects.requireNonNull(getUsers, "getUsers");
        this.getReservations = Objects.requireNonNull(getReservations, "getReservations");
        this.getRides = Objects.requireNonNull(getRides, "getRides");
        this.getFleet = Objects.requireNonNull(getFleet, "getFleet");
        this.getMaintenance = Objects.requireNonNull(getMaintenance, "getMaintenance");
        this.getOperations = Objects.requireNonNull(getOperations, "getOperations");
        this.getDemand = Objects.requireNonNull(getDemand, "getDemand");
        this.parser = Objects.requireNonNull(parser, "parser");
    }

    public void getSummary(Context ctx) {
        Caller caller = AnalyticsHttpApi.caller(ctx);
        GetAnalyticsSummary.Query query = parser.parseSummary(ctx, caller);
        switch (getSummary.execute(query)) {
            case GetAnalyticsSummary.Result.Success(var summary) ->
                    ctx.status(HttpStatus.OK).json(AnalyticsSummaryResponse.from(summary));
            case GetAnalyticsSummary.Result.Forbidden() -> throw ApiProblem.forbidden();
        }
    }

    public void getUsers(Context ctx) {
        Caller caller = AnalyticsHttpApi.caller(ctx);
        GetUsersDataMart.Query query = parser.parseUsers(ctx, caller);
        switch (getUsers.execute(query)) {
            case GetUsersDataMart.Result.Success(var page) ->
                    ctx.status(HttpStatus.OK).json(UsersDataMartResponse.from(page));
            case GetUsersDataMart.Result.Forbidden() -> throw ApiProblem.forbidden();
        }
    }

    public void getReservations(Context ctx) {
        Caller caller = AnalyticsHttpApi.caller(ctx);
        GetReservationsDataMart.Query query = parser.parseReservations(ctx, caller);
        switch (getReservations.execute(query)) {
            case GetReservationsDataMart.Result.Success(var view) ->
                    ctx.status(HttpStatus.OK).json(ReservationsDataMartResponse.from(view));
            case GetReservationsDataMart.Result.Forbidden() -> throw ApiProblem.forbidden();
        }
    }

    public void getRides(Context ctx) {
        Caller caller = AnalyticsHttpApi.caller(ctx);
        GetRidesDataMart.Query query = parser.parseRides(ctx, caller);
        switch (getRides.execute(query)) {
            case GetRidesDataMart.Result.Success(var view) ->
                    ctx.status(HttpStatus.OK).json(RidesDataMartResponse.from(view));
            case GetRidesDataMart.Result.Forbidden() -> throw ApiProblem.forbidden();
        }
    }

    public void getFleet(Context ctx) {
        Caller caller = AnalyticsHttpApi.caller(ctx);
        GetFleetDataMart.Query query = parser.parseFleet(ctx, caller);
        switch (getFleet.execute(query)) {
            case GetFleetDataMart.Result.Success(var view) ->
                    ctx.status(HttpStatus.OK).json(FleetDataMartResponse.from(view));
            case GetFleetDataMart.Result.Forbidden() -> throw ApiProblem.forbidden();
        }
    }

    public void getMaintenance(Context ctx) {
        Caller caller = AnalyticsHttpApi.caller(ctx);
        GetMaintenanceDataMart.Query query = parser.parseMaintenance(ctx, caller);
        switch (getMaintenance.execute(query)) {
            case GetMaintenanceDataMart.Result.Success(var view) ->
                    ctx.status(HttpStatus.OK).json(MaintenanceDataMartResponse.from(view));
            case GetMaintenanceDataMart.Result.Forbidden() -> throw ApiProblem.forbidden();
        }
    }

    public void getOperations(Context ctx) {
        Caller caller = AnalyticsHttpApi.caller(ctx);
        GetOperationsDataMart.Query query = parser.parseOperations(ctx, caller);
        switch (getOperations.execute(query)) {
            case GetOperationsDataMart.Result.Success(var view) ->
                    ctx.status(HttpStatus.OK).json(OperationsDataMartResponse.from(view));
            case GetOperationsDataMart.Result.Forbidden() -> throw ApiProblem.forbidden();
        }
    }

    public void getDemand(Context ctx) {
        Caller caller = AnalyticsHttpApi.caller(ctx);
        GetDemandDataMart.Query query = parser.parseDemand(ctx, caller);
        switch (getDemand.execute(query)) {
            case GetDemandDataMart.Result.Success(var view) ->
                    ctx.status(HttpStatus.OK).json(DemandDataMartResponse.from(view));
            case GetDemandDataMart.Result.Forbidden() -> throw ApiProblem.forbidden();
        }
    }
}
