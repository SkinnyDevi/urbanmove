package com.urbanmove.history.interfaces.http;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.javalin.http.Context;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

import com.urbanmove.history.application.GetUserHistoryUseCase;
import com.urbanmove.history.application.GetVehicleHistoryUseCase;
import com.urbanmove.history.application.ListHistoryEventsUseCase;
import com.urbanmove.history.application.port.HistoryPage;
import com.urbanmove.history.application.port.HistoryQuery;
import com.urbanmove.history.domain.HistoryEventType;
import com.urbanmove.history.domain.UserId;
import com.urbanmove.history.domain.VehicleId;
import com.urbanmove.history.domain.ZoneId;
import com.urbanmove.history.interfaces.http.ApiProblem.FieldError;

/** Adaptador REST de docs/contracts/openapi/history.yaml. */
public final class HistoryHandlers {
    private final ListHistoryEventsUseCase listEvents;
    private final GetVehicleHistoryUseCase getVehicleHistory;
    private final GetUserHistoryUseCase getUserHistory;
    private final ObjectMapper json;

    public HistoryHandlers(ListHistoryEventsUseCase listEvents,
                           GetVehicleHistoryUseCase getVehicleHistory,
                           GetUserHistoryUseCase getUserHistory,
                           ObjectMapper json) {
        this.listEvents = Objects.requireNonNull(listEvents);
        this.getVehicleHistory = Objects.requireNonNull(getVehicleHistory);
        this.getUserHistory = Objects.requireNonNull(getUserHistory);
        this.json = Objects.requireNonNull(json);
    }

    public void listEvents(Context ctx) {
        List<FieldError> errors = new ArrayList<>();
        UserId userId = query("userId", ctx.queryParam("userId"), UserId::new, errors);
        VehicleId vehicleId = query("vehicleId", ctx.queryParam("vehicleId"), VehicleId::new, errors);
        ZoneId zoneId = query("zoneId", ctx.queryParam("zoneId"), ZoneId::new, errors);
        HistoryEventType eventType = query("eventType", ctx.queryParam("eventType"), HistoryHandlers::parseEventType, errors);
        UUID correlationId = query("correlationId", ctx.queryParam("correlationId"), UUID::fromString, errors);
        Instant from = query("from", ctx.queryParam("from"), Instant::parse, errors);
        Instant to = query("to", ctx.queryParam("to"), Instant::parse, errors);
        Integer limit = query("limit", ctx.queryParam("limit"), HistoryHandlers::limit, errors);

        if (from != null && to != null && from.isAfter(to)) 
            errors.add(new FieldError("from", "must not be after to"));
        
        if (!errors.isEmpty()) 
            throw ApiProblem.validation(errors);

        HistoryQuery query = new HistoryQuery(
                userId, vehicleId, zoneId, eventType, correlationId, from, to,
                limit == null ? HistoryQuery.DEFAULT_LIMIT : limit,
                ctx.queryParam("cursor"));
        HistoryPage page = listEvents.execute(query);
        ctx.json(new HistoryResponses.EventPage(toItems(page), page.nextCursor()));
    }

    public void getVehicleHistory(Context ctx) {
        VehicleId vehicleId;
        try {
            vehicleId = new VehicleId(ctx.pathParam("vehicleId"));
        } catch (IllegalArgumentException exception) {
            throw ApiProblem.validation("vehicleId", exception.getMessage());
        }

        HistoryQuery query = parseTimelineQuery(ctx);
        HistoryPage page = getVehicleHistory.execute(vehicleId, query);
        ctx.json(new HistoryResponses.VehiclePage(vehicleId.value(), toItems(page), page.nextCursor()));
    }

    public void getUserHistory(Context ctx) {
        UserId userId;
        try {
            userId = new UserId(ctx.pathParam("userId"));
        } catch (IllegalArgumentException exception) {
            throw ApiProblem.validation("userId", exception.getMessage());
        }

        JwtVerifier.AuthenticatedUser user = HistoryHttpApi.user(ctx);
        if (!user.isAdmin() && !userId.value().equals(user.userId())) 
            throw ApiProblem.forbidden("Users can only access their own history");

        HistoryQuery query = parseTimelineQuery(ctx);
        HistoryPage page = getUserHistory.execute(userId, query);
        ctx.json(new HistoryResponses.UserPage(userId.value(), toItems(page), page.nextCursor()));
    }

    private HistoryQuery parseTimelineQuery(Context ctx) {
        List<FieldError> errors = new ArrayList<>();
        HistoryEventType eventType = query("eventType", ctx.queryParam("eventType"), HistoryHandlers::parseEventType, errors);
        Instant from = query("from", ctx.queryParam("from"), Instant::parse, errors);
        Instant to = query("to", ctx.queryParam("to"), Instant::parse, errors);
        Integer limit = query("limit", ctx.queryParam("limit"), HistoryHandlers::limit, errors);

        if (from != null && to != null && from.isAfter(to))
            errors.add(new FieldError("from", "must not be after to"));
    
        if (!errors.isEmpty())
            throw ApiProblem.validation(errors);

        return HistoryQuery.forTimeline(
                eventType, from, to,
                limit == null ? HistoryQuery.DEFAULT_LIMIT : limit,
                ctx.queryParam("cursor"));
    }

    private List<HistoryResponses.EventItem> toItems(HistoryPage page) {
        return page.items().stream().map(event -> HistoryResponses.EventItem.from(event, json)).toList();
    }

    private static HistoryEventType parseEventType(String value) {
        return HistoryEventType.fromName(value)
                .orElseThrow(() -> new IllegalArgumentException("Invalid eventType: " + value));
    }

    private static <T> T query(String name, String value, Function<String, T> parser, List<FieldError> errors) {
        if (value == null || value.isBlank())
            return null;
		
        try {
            return parser.apply(value);
        } catch (DateTimeParseException | IllegalArgumentException exception) {
            errors.add(new FieldError(name, "is not valid: " + value));
            return null;
        }
    }

    private static Integer limit(String value) {
        int limit = Integer.parseInt(value);
        if (limit < 1 || limit > HistoryQuery.MAX_LIMIT)
            throw new IllegalArgumentException("must be between 1 and " + HistoryQuery.MAX_LIMIT);
    
        return limit;
    }
}
