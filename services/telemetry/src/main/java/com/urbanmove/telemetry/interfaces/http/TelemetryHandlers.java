package com.urbanmove.telemetry.interfaces.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.telemetry.application.GetTelemetryUseCase;
import com.urbanmove.telemetry.application.ListTelemetryUseCase;
import com.urbanmove.telemetry.application.RecordReadingsUseCase;
import com.urbanmove.telemetry.application.port.TelemetryPage;
import com.urbanmove.telemetry.application.port.TelemetryQuery;
import com.urbanmove.telemetry.domain.ZoneId;
import io.javalin.http.Context;
import java.util.Objects;

/** Rutas REST de telemetry.yaml: lotes de lecturas, listado por zona y detalle de un vehículo. */
public final class TelemetryHandlers {
    private final RecordReadingsUseCase record;
    private final ListTelemetryUseCase list;
    private final GetTelemetryUseCase get;
    private final ReadingsParser parser;

    public TelemetryHandlers(RecordReadingsUseCase record, ListTelemetryUseCase list, GetTelemetryUseCase get,
                             ObjectMapper json) {
        this.record = Objects.requireNonNull(record);
        this.list = Objects.requireNonNull(list);
        this.get = Objects.requireNonNull(get);
        this.parser = new ReadingsParser(json);
    }

    public void ingestReadings(Context ctx) {
        ctx.json(TelemetryResponse.Results.from(record.execute(parser.parse(ctx), RequestContext.correlationId(ctx))));
    }

    public void listVehicles(Context ctx) {
        ZoneId zone = required(ctx, "zoneId");
        Integer below = number(ctx, "batteryBelow");
        Integer limit = number(ctx, "limit");
        TelemetryQuery query;
        try {
            query = new TelemetryQuery(zone, below, limit == null ? TelemetryQuery.DEFAULT_LIMIT : limit,
                    ctx.queryParam("cursor"));
        } catch (IllegalArgumentException e) {
            throw ApiProblem.validation("query", e.getMessage());
        }
        TelemetryPage page = list.execute(query);
        ctx.json(new TelemetryResponse.Page(page.items().stream().map(TelemetryResponse::from).toList(),
                page.nextCursor()));
    }

    public void getVehicle(Context ctx) {
        ctx.json(TelemetryResponse.from(get.execute(RequestContext.vehicleId(ctx))));
    }

    private static ZoneId required(Context ctx, String name) {
        String value = ctx.queryParam(name);
        try {
            return new ZoneId(value);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw ApiProblem.validation(name, "is required and must be a zone id");
        }
    }

    private static Integer number(Context ctx, String name) {
        String value = ctx.queryParam(name);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw ApiProblem.validation(name, "must be an integer");
        }
    }
}
