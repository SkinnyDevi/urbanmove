package com.urbanmove.analytics.infrastructure.in.http;

import com.urbanmove.analytics.architecture.model.ParseResult;
import com.urbanmove.analytics.architecture.model.access.Caller;
import com.urbanmove.analytics.architecture.model.common.InstantRange;
import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.RelocationStrategy;
import com.urbanmove.analytics.architecture.model.common.TimeSlotLabel;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.demand.DemandGrain;
import com.urbanmove.analytics.architecture.model.users.UserSortField;
import com.urbanmove.analytics.architecture.ports.in.demand.GetDemandDataMart;
import com.urbanmove.analytics.architecture.ports.in.fleet.GetFleetDataMart;
import com.urbanmove.analytics.architecture.ports.in.maintenance.GetMaintenanceDataMart;
import com.urbanmove.analytics.architecture.ports.in.operations.GetOperationsDataMart;
import com.urbanmove.analytics.architecture.ports.in.reservations.GetReservationsDataMart;
import com.urbanmove.analytics.architecture.ports.in.rides.GetRidesDataMart;
import com.urbanmove.analytics.architecture.ports.in.summary.GetAnalyticsSummary;
import com.urbanmove.analytics.architecture.ports.in.users.GetUsersDataMart;
import com.urbanmove.analytics.infrastructure.in.http.ApiProblem.FieldError;

import io.javalin.http.Context;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.Function;

/** Validador acumulado de parámetros HTTP de consulta según `docs/contracts/openapi/analytics.yaml`. */
public final class RequestParser {

    private static final int DEFAULT_LIMIT = 50;
    private static final int MIN_LIMIT = 1;
    private static final int MAX_LIMIT = 200;
    private static final String CURSOR_PREFIX = "offset=";

    public GetAnalyticsSummary.Query parseSummary(Context ctx, Caller caller) {
        List<FieldError> errors = new ArrayList<>();
        PeriodType periodType = parseOptionalOrDefault(
                ctx.queryParam("periodType"), "periodType", PeriodType::parse, PeriodType.DAY, errors);
        PeriodId period = parseOptional(ctx.queryParam("period"), "period", PeriodId::parse, errors);
        throwIfErrors(errors);
        return new GetAnalyticsSummary.Query(caller, periodType, period);
    }

    public GetUsersDataMart.Query parseUsers(Context ctx, Caller caller) {
        List<FieldError> errors = new ArrayList<>();
        PeriodType periodType = parseOptionalOrDefault(
                ctx.queryParam("periodType"), "periodType", PeriodType::parse, PeriodType.DAY, errors);
        PeriodId period = parseOptional(ctx.queryParam("period"), "period", PeriodId::parse, errors);
        UserSortField sortBy = parseOptionalOrDefault(
                ctx.queryParam("sortBy"), "sortBy", UserSortField::parse, UserSortField.RIDES_COUNT, errors);
        int limit = parseLimit(ctx.queryParam("limit"), errors);
        String cursor = parseCursor(ctx.queryParam("cursor"), errors);
        throwIfErrors(errors);
        return new GetUsersDataMart.Query(caller, periodType, period, sortBy, limit, cursor);
    }

    public GetReservationsDataMart.Query parseReservations(Context ctx, Caller caller) {
        List<FieldError> errors = new ArrayList<>();
        PeriodType periodType = parseOptionalOrDefault(
                ctx.queryParam("periodType"), "periodType", PeriodType::parse, PeriodType.DAY, errors);
        PeriodId period = parseOptional(ctx.queryParam("period"), "period", PeriodId::parse, errors);
        ZoneId zoneId = parseOptional(ctx.queryParam("zoneId"), "zoneId", ZoneId::parse, errors);
        VehicleType vehicleType =
                parseOptional(ctx.queryParam("vehicleType"), "vehicleType", VehicleType::parse, errors);
        throwIfErrors(errors);
        return new GetReservationsDataMart.Query(caller, periodType, period, zoneId, vehicleType);
    }

    public GetRidesDataMart.Query parseRides(Context ctx, Caller caller) {
        List<FieldError> errors = new ArrayList<>();
        PeriodType periodType = parseOptionalOrDefault(
                ctx.queryParam("periodType"), "periodType", PeriodType::parse, PeriodType.DAY, errors);
        PeriodId period = parseOptional(ctx.queryParam("period"), "period", PeriodId::parse, errors);
        ZoneId originZoneId =
                parseOptional(ctx.queryParam("originZoneId"), "originZoneId", ZoneId::parse, errors);
        ZoneId destinationZoneId =
                parseOptional(ctx.queryParam("destinationZoneId"), "destinationZoneId", ZoneId::parse, errors);
        VehicleType vehicleType =
                parseOptional(ctx.queryParam("vehicleType"), "vehicleType", VehicleType::parse, errors);
        TimeSlotLabel timeSlot =
                parseOptional(ctx.queryParam("timeSlot"), "timeSlot", TimeSlotLabel::parse, errors);
        throwIfErrors(errors);
        return new GetRidesDataMart.Query(
                caller, periodType, period, originZoneId, destinationZoneId, vehicleType, timeSlot);
    }

    public GetFleetDataMart.Query parseFleet(Context ctx, Caller caller) {
        List<FieldError> errors = new ArrayList<>();
        ZoneId zoneId = parseOptional(ctx.queryParam("zoneId"), "zoneId", ZoneId::parse, errors);
        VehicleType vehicleType =
                parseOptional(ctx.queryParam("vehicleType"), "vehicleType", VehicleType::parse, errors);
        throwIfErrors(errors);
        return new GetFleetDataMart.Query(caller, zoneId, vehicleType);
    }

    public GetMaintenanceDataMart.Query parseMaintenance(Context ctx, Caller caller) {
        List<FieldError> errors = new ArrayList<>();
        PeriodType periodType = parseOptionalOrDefault(
                ctx.queryParam("periodType"), "periodType", PeriodType::parse, PeriodType.DAY, errors);
        PeriodId period = parseOptional(ctx.queryParam("period"), "period", PeriodId::parse, errors);
        ZoneId zoneId = parseOptional(ctx.queryParam("zoneId"), "zoneId", ZoneId::parse, errors);
        VehicleType vehicleType =
                parseOptional(ctx.queryParam("vehicleType"), "vehicleType", VehicleType::parse, errors);
        throwIfErrors(errors);
        return new GetMaintenanceDataMart.Query(caller, periodType, period, zoneId, vehicleType);
    }

    public GetOperationsDataMart.Query parseOperations(Context ctx, Caller caller) {
        List<FieldError> errors = new ArrayList<>();
        PeriodType periodType = parseOptionalOrDefault(
                ctx.queryParam("periodType"), "periodType", PeriodType::parse, PeriodType.DAY, errors);
        PeriodId period = parseOptional(ctx.queryParam("period"), "period", PeriodId::parse, errors);
        ZoneId sourceZoneId =
                parseOptional(ctx.queryParam("sourceZoneId"), "sourceZoneId", ZoneId::parse, errors);
        ZoneId targetZoneId =
                parseOptional(ctx.queryParam("targetZoneId"), "targetZoneId", ZoneId::parse, errors);
        VehicleType vehicleType =
                parseOptional(ctx.queryParam("vehicleType"), "vehicleType", VehicleType::parse, errors);
        RelocationStrategy strategy =
                parseOptional(ctx.queryParam("strategy"), "strategy", RelocationStrategy::parse, errors);
        throwIfErrors(errors);
        return new GetOperationsDataMart.Query(
                caller, periodType, period, sourceZoneId, targetZoneId, vehicleType, strategy);
    }

    public GetDemandDataMart.Query parseDemand(Context ctx, Caller caller) {
        List<FieldError> errors = new ArrayList<>();
        DemandGrain grain = parseOptionalOrDefault(
                ctx.queryParam("grain"), "grain", DemandGrain::parse, DemandGrain.ZONE_HOUR_TYPE, errors);
        ZoneId zoneId = parseOptional(ctx.queryParam("zoneId"), "zoneId", ZoneId::parse, errors);
        VehicleType vehicleType =
                parseOptional(ctx.queryParam("vehicleType"), "vehicleType", VehicleType::parse, errors);
        Instant from = parseInstant(ctx.queryParam("from"), "from", errors);
        Instant to = parseInstant(ctx.queryParam("to"), "to", errors);
        if (from != null && to != null && from.isAfter(to)) {
            errors.add(new FieldError("from", "must not be after 'to'"));
        }
        boolean onlyHotspots = parseBoolean(ctx.queryParam("onlyHotspots"), "onlyHotspots", false, errors);
        throwIfErrors(errors);
        return new GetDemandDataMart.Query(
                caller, grain, zoneId, vehicleType, new InstantRange(from, to), onlyHotspots);
    }

    private static <T> T parseOptional(
            String raw,
            String field,
            Function<String, ParseResult<T>> parser,
            List<FieldError> errors) {
        if (raw == null) {
            return null;
        }

        return switch (parser.apply(raw)) {
            case ParseResult.Valid<T>(T value) -> value;
            case ParseResult.Invalid<T>(String reason) -> {
                errors.add(new FieldError(field, reason));
                yield null;
            }
        };
    }

    private static <T> T parseOptionalOrDefault(
            String raw,
            String field,
            Function<String, ParseResult<T>> parser,
            T defaultValue,
            List<FieldError> errors) {
        if (raw == null) {
            return defaultValue;
        }

        T parsed = parseOptional(raw, field, parser, errors);
        return parsed != null ? parsed : defaultValue;
    }

    private static int parseLimit(String raw, List<FieldError> errors) {
        if (raw == null) {
            return DEFAULT_LIMIT;
        }

        int parsed;
        try {
            parsed = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            errors.add(new FieldError("limit", "must be an integer between 1 and 200"));
            return DEFAULT_LIMIT;
        }

        if (parsed < MIN_LIMIT || parsed > MAX_LIMIT) {
            errors.add(new FieldError("limit", "must be between 1 and 200"));
            return DEFAULT_LIMIT;
        }

        return parsed;
    }

    private static String parseCursor(String raw, List<FieldError> errors) {
        if (raw == null) {
            return null;
        }

        if (raw.isBlank()) {
            errors.add(new FieldError("cursor", "must be a valid pagination cursor"));
            return null;
        }

        try {
            String decoded = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8);
            if (!decoded.startsWith(CURSOR_PREFIX)) {
                errors.add(new FieldError("cursor", "must be a valid pagination cursor"));
                return null;
            }

            int offset = Integer.parseInt(decoded.substring(CURSOR_PREFIX.length()));
            if (offset < 0) {
                errors.add(new FieldError("cursor", "must be a valid pagination cursor"));
                return null;
            }

            return raw;
        } catch (IllegalArgumentException e) {
            errors.add(new FieldError("cursor", "must be a valid pagination cursor"));
            return null;
        }
    }

    private static Instant parseInstant(String raw, String field, List<FieldError> errors) {
        if (raw == null) {
            return null;
        }

        try {
            return Instant.parse(raw);
        } catch (DateTimeParseException e) {
            errors.add(new FieldError(field, "must be a valid ISO-8601 date-time"));
            return null;
        }
    }

    private static boolean parseBoolean(
            String raw, String field, boolean defaultValue, List<FieldError> errors) {
        if (raw == null) {
            return defaultValue;
        }

        if ("true".equals(raw)) {
            return true;
        }
		
        if ("false".equals(raw)) {
            return false;
        }
        errors.add(new FieldError(field, "must be a boolean (true or false)"));
        return defaultValue;
    }

    private static void throwIfErrors(List<FieldError> errors) {
        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
    }
}
