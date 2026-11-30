package com.urbanmove.maintenance.interfaces.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.maintenance.application.CommandResult;
import com.urbanmove.maintenance.application.OpenMaintenanceOrderUseCase;
import com.urbanmove.maintenance.application.OpenOrderCommand;
import com.urbanmove.maintenance.application.OrderActionCommand;
import com.urbanmove.maintenance.application.PerformOrderActionUseCase;
import com.urbanmove.maintenance.domain.Identifiers.TechnicianId;
import com.urbanmove.maintenance.domain.Identifiers.VehicleId;
import com.urbanmove.maintenance.domain.Identifiers.ZoneId;
import com.urbanmove.maintenance.domain.MaintenanceAction;
import com.urbanmove.maintenance.domain.MaintenanceOrder;
import com.urbanmove.maintenance.domain.MaintenanceReason;
import com.urbanmove.maintenance.domain.VehicleType;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Adaptador REST de las operaciones de docs/contracts/openapi/maintenance.yaml: abrir una orden y sus acciones. */
public final class OrderActionHandlers {
    private final OpenMaintenanceOrderUseCase open;
    private final PerformOrderActionUseCase act;
    private final RequestParser parser;

    public OrderActionHandlers(OpenMaintenanceOrderUseCase open, PerformOrderActionUseCase act, ObjectMapper json) {
        this.open = Objects.requireNonNull(open);
        this.act = Objects.requireNonNull(act);
        this.parser = new RequestParser(json);
    }

    public void openOrder(Context ctx) {
        String key = RequestParser.idempotencyKey(ctx);
        RequestParser.Body body = parser.body(ctx,
                Set.of("vehicleId", "vehicleType", "reason", "zoneId", "notes", "triggeredByEventId"));
        VehicleId vehicleId = body.required("vehicleId", VehicleId::new);
        VehicleType vehicleType = body.required("vehicleType", RequestParser.enumValue(VehicleType.class));
        MaintenanceReason reason = body.required("reason", RequestParser.enumValue(MaintenanceReason.class));
        ZoneId zoneId = body.required("zoneId", ZoneId::new);
        String notes = body.optional("notes", RequestParser.text(0, MaintenanceOrder.MAX_NOTES));
        UUID triggeredBy = body.optional("triggeredByEventId", UUID::fromString);
        body.validate();

        CommandResult result = open.execute(new OpenOrderCommand(key, MaintenanceHttpApi.correlationId(ctx),
                vehicleId, vehicleType, reason, zoneId, notes, triggeredBy));
        if (!result.replayed()) {
            ctx.header("Location", "/maintenance-orders/" + result.order().orderId().value());
        }
        ctx.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED).json(OrderResponse.from(result.order()));
    }

    public void withdraw(Context ctx) {
        TechnicianId technician;
        try {
            technician = new TechnicianId(MaintenanceHttpApi.user(ctx).userId());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw ApiProblem.forbidden("The JWT subject is not a valid technician id");
        }
        respond(ctx, act.execute(new OrderActionCommand(RequestParser.idempotencyKey(ctx),
                MaintenanceHttpApi.correlationId(ctx), RequestParser.orderId(ctx), MaintenanceAction.WITHDRAW_FOR_MAINTENANCE,
                technician, null, null)));
    }

    public void startCharging(Context ctx) {
        simpleAction(ctx, MaintenanceAction.START_CHARGING);
    }

    public void startRepair(Context ctx) {
        simpleAction(ctx, MaintenanceAction.START_REPAIR);
    }

    public void markReady(Context ctx) {
        simpleAction(ctx, MaintenanceAction.MARK_READY_FOR_SERVICE);
    }

    public void returnToService(Context ctx) {
        String key = RequestParser.idempotencyKey(ctx);
        RequestParser.Body body = parser.body(ctx, Set.of("zoneId"));
        ZoneId zone = body.required("zoneId", ZoneId::new);
        body.validate();
        respond(ctx, act.execute(new OrderActionCommand(key, MaintenanceHttpApi.correlationId(ctx), RequestParser.orderId(ctx),
                MaintenanceAction.RETURN_TO_SERVICE, null, zone, null)));
    }

    public void cancel(Context ctx) {
        String key = RequestParser.idempotencyKey(ctx);
        RequestParser.Body body = parser.body(ctx, Set.of("reason"));
        String reason = body.required("reason", RequestParser.text(1, MaintenanceOrder.MAX_REASON));
        body.validate();
        respond(ctx, act.execute(new OrderActionCommand(key, MaintenanceHttpApi.correlationId(ctx), RequestParser.orderId(ctx),
                MaintenanceAction.CANCEL, null, null, reason)));
    }

    private void simpleAction(Context ctx, MaintenanceAction action) {
        respond(ctx, act.execute(OrderActionCommand.simple(RequestParser.idempotencyKey(ctx),
                MaintenanceHttpApi.correlationId(ctx), RequestParser.orderId(ctx), action)));
    }

    private static void respond(Context ctx, CommandResult result) {
        ctx.json(OrderResponse.from(result.order()));
    }
}
