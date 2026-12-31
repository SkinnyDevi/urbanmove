package com.urbanmove.incidents.infrastructure.out.maintenance;

import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.ParseResult;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.ports.out.maintenance.ActiveOrderReply;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import com.urbanmove.incidents.architecture.ports.out.maintenance.OpenOrderReply;
import com.urbanmove.incidents.infrastructure.http.JsonObject;
import com.urbanmove.incidents.infrastructure.http.reply.Received;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Optional;

/** Respuesta de `maintenance`, que significa una cosa u otra según lo que se le pidió. */
record MaintenanceReply(Received reply) {

    private static final int OK = 200;
    private static final int CREATED = 201;
    private static final int REPLAYED = 200;
    private static final int FIRST_CLIENT_ERROR = 400;
    private static final int CONFLICT = 409;
    private static final String ACTIVE_ORDER_EXISTS = "/problems/active-order-exists";

    /** Respuesta a `POST /maintenance-orders`. */
    OpenOrderReply toOpenOrderReply() {
        if (reply.status() == CREATED || reply.status() == REPLAYED) {
            return opened();
        }
        return saysActiveOrderExists() ? activeOrder() : toFailure();
    }

    /** Respuesta a la búsqueda de la orden activa de un vehículo. */
    ActiveOrderReply toActiveOrderReply() {
        if (reply.status() != OK) {
            return toFailure();
        }
        Optional<List<JsonObject>> orders = JsonObject.parse(reply.body()).flatMap(page -> page.objects("items"));
        return orders.isPresent() ? firstOf(orders.get()) : new MaintenanceFailure.UnreadableReply();
    }

    private OpenOrderReply opened() {
        Optional<MaintenanceOrderId> orderId = orderIdIn("maintenanceOrderId");
        return orderId.isPresent()
                ? new OpenOrderReply.OrderOpened(orderId.get())
                : new MaintenanceFailure.UnreadableReply();
    }

    private boolean saysActiveOrderExists() {
        return reply.status() == CONFLICT
                && problemType().filter(ACTIVE_ORDER_EXISTS::equals).isPresent();
    }

    private OpenOrderReply activeOrder() {
        Optional<MaintenanceOrderId> orderId = orderIdIn("existingOrderId");
        return orderId.isPresent()
                ? new OpenOrderReply.ActiveOrder(orderId.get())
                : new OpenOrderReply.ActiveOrderUnidentified();
    }

    private Optional<MaintenanceOrderId> orderIdIn(String field) {
        return JsonObject.parse(reply.body()).flatMap(body -> body.value(field, MaintenanceOrderId::parse));
    }

    /** Un vehículo tiene como mucho una orden activa. */
    private static ActiveOrderReply firstOf(List<JsonObject> orders) {
        if (orders.isEmpty()) {
            return new ActiveOrderReply.NoActiveOrder();
        }
        Optional<MaintenanceOrderId> orderId =
                orders.getFirst().value("maintenanceOrderId", MaintenanceOrderId::parse);
        return orderId.isPresent()
                ? new ActiveOrderReply.OrderFound(orderId.get())
                : new MaintenanceFailure.UnreadableReply();
    }

    /** Respuesta que no trae lo que se le pidió. */
    private MaintenanceFailure toFailure() {
        if (reply.isServerError()) {
            return new MaintenanceFailure.ServerFailure();
        }
        if (reply.isOverload()) {
            return new MaintenanceFailure.Overloaded();
        }
        if (reply.isRequestTimeout()) {
            return new MaintenanceFailure.Unreachable();
        }
        return isUnreadable() ? new MaintenanceFailure.UnreadableReply() : refused();
    }

    private boolean isUnreadable() {
        return reply.status() < FIRST_CLIENT_ERROR || (reply.status() == CONFLICT && problemType().isEmpty());
    }

    /** Identificador RFC 7807 del error, si la respuesta trae uno legible. */
    private Optional<String> problemType() {
        return JsonObject.parse(reply.body()).flatMap(problem -> problem.value("type", MaintenanceReply::uriReference));
    }

    /** Lo lee el usuario que reportó la incidencia, así que solo lleva el estado HTTP y el tipo de error. */
    private MaintenanceFailure refused() {
        String detail = problemType().map(type -> reply.summary() + " " + type).orElseGet(reply::summary);
        return new MaintenanceFailure.Refused(detail);
    }

    private static ParseResult<String> uriReference(String raw) {
        try {
            String reference = new URI(raw).toString();
            return reference.isEmpty()
                    ? new Invalid<>("must not be empty")
                    : new Valid<>(reference);
        } catch (URISyntaxException invalid) {
            return new Invalid<>("must be a URI reference");
        }
    }
}
