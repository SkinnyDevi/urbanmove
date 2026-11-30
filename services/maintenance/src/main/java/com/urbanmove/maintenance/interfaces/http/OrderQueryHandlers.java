package com.urbanmove.maintenance.interfaces.http;

import com.urbanmove.maintenance.application.GetMaintenanceOrderUseCase;
import com.urbanmove.maintenance.application.ListMaintenanceOrdersUseCase;
import com.urbanmove.maintenance.application.port.OrderPage;
import com.urbanmove.maintenance.application.port.OrderSearch;
import com.urbanmove.maintenance.domain.Identifiers.TechnicianId;
import com.urbanmove.maintenance.domain.Identifiers.VehicleId;
import com.urbanmove.maintenance.domain.Identifiers.ZoneId;
import com.urbanmove.maintenance.domain.MaintenanceOrderStatus;
import com.urbanmove.maintenance.interfaces.http.ApiProblem.FieldError;
import io.javalin.http.Context;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/** Adaptador REST de las consultas de docs/contracts/openapi/maintenance.yaml: listar órdenes y ver una. */
public final class OrderQueryHandlers {
    private final GetMaintenanceOrderUseCase get;
    private final ListMaintenanceOrdersUseCase list;

    public OrderQueryHandlers(GetMaintenanceOrderUseCase get, ListMaintenanceOrdersUseCase list) {
        this.get = Objects.requireNonNull(get);
        this.list = Objects.requireNonNull(list);
    }

    public void listOrders(Context ctx) {
        List<FieldError> errors = new ArrayList<>();
        Set<MaintenanceOrderStatus> statuses = EnumSet.noneOf(MaintenanceOrderStatus.class);
        String statusParam = ctx.queryParam("status");
        if (statusParam != null && !statusParam.isBlank()) {
            for (String value : statusParam.split(",")) {
                MaintenanceOrderStatus status = query("status", value.trim(),
                        RequestParser.enumValue(MaintenanceOrderStatus.class), errors);
                if (status != null) {
                    statuses.add(status);
                }
            }
        }
        ZoneId zone = query("zoneId", ctx.queryParam("zoneId"), ZoneId::new, errors);
        VehicleId vehicle = query("vehicleId", ctx.queryParam("vehicleId"), VehicleId::new, errors);
        TechnicianId technician = query("technicianId", ctx.queryParam("technicianId"), TechnicianId::new, errors);
        Integer limit = query("limit", ctx.queryParam("limit"), OrderQueryHandlers::limit, errors);
        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        OrderPage page = list.execute(new OrderSearch(statuses, zone, vehicle, technician,
                limit == null ? OrderSearch.DEFAULT_LIMIT : limit, ctx.queryParam("cursor")));
        ctx.json(new OrderResponse.Page(page.items().stream().map(OrderResponse::from).toList(), page.nextCursor()));
    }

    public void getOrder(Context ctx) {
        ctx.json(OrderResponse.from(get.execute(RequestParser.orderId(ctx))));
    }

    private static <T> T query(String name, String value, Function<String, T> parser, List<FieldError> errors) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return parser.apply(value);
        } catch (IllegalArgumentException e) {
            errors.add(new FieldError(name, e.getMessage()));
            return null;
        }
    }

    private static Integer limit(String value) {
        int limit;
        try {
            limit = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("must be an integer");
        }
        if (limit < 1 || limit > OrderSearch.MAX_LIMIT) {
            throw new IllegalArgumentException("must be between 1 and " + OrderSearch.MAX_LIMIT);
        }
        return limit;
    }
}
