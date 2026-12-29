package com.urbanmove.incidents.infrastructure.out.maintenance;

import static com.urbanmove.incidents.contract.MaintenanceReplies.activeOrderExists;
import static com.urbanmove.incidents.contract.MaintenanceReplies.created;
import static com.urbanmove.incidents.contract.MaintenanceReplies.found;
import static com.urbanmove.incidents.contract.MaintenanceReplies.problem;
import static com.urbanmove.incidents.contract.MaintenanceReplies.replayed;
import static com.urbanmove.incidents.contract.MaintenanceReplies.unidentifiedActiveOrder;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.ports.out.maintenance.ActiveOrderReply;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import com.urbanmove.incidents.architecture.ports.out.maintenance.OpenOrderReply;
import com.urbanmove.incidents.http.StubReply;
import com.urbanmove.incidents.http.StubServer;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Significado de cada respuesta de `maintenance`, siempre con una sola llamada. */
class MaintenanceRepliesTest {

    private static final MaintenanceOrderId ORDER = new MaintenanceOrderId("mnt-7");
    private static final MaintenanceFailure UNREADABLE = new MaintenanceFailure.UnreadableReply();
    private static final OpenOrderReply UNIDENTIFIED = new OpenOrderReply.ActiveOrderUnidentified();

    @ParameterizedTest
    @MethodSource({"openingReplies", "failures"})
    void openingAnOrder(StubReply reply, OpenOrderReply expected) {
        try (StubServer server = new StubServer(request -> reply)) {
            assertEquals(expected, MaintenanceAdapter.callingTo(server.url()).open());
            assertEquals(1, server.requests().size());
        }
    }

    @ParameterizedTest
    @MethodSource({"searchReplies", "failures"})
    void searchingTheActiveOrder(StubReply reply, ActiveOrderReply expected) {
        try (StubServer server = new StubServer(request -> reply)) {
            assertEquals(expected, MaintenanceAdapter.callingTo(server.url()).findActive());
            assertEquals(1, server.requests().size());
        }
    }

    private static Stream<Arguments> openingReplies() {
        String otherOrder = "{\"type\": \"/problems/active-order-exists\", \"existingOrderId\": %s}";
        return Stream.of(
                arguments(created("mnt-7"), new OpenOrderReply.OrderOpened(ORDER)),
                arguments(replayed("mnt-7"), new OpenOrderReply.OrderOpened(ORDER)),
                arguments(StubReply.of(201, "{\"maintenanceOrderId\": \"NOT VALID\"}"), UNREADABLE),
                arguments(StubReply.of(200, "{}"), UNREADABLE),
                arguments(StubReply.of(202, created("mnt-7").body()), UNREADABLE),
                arguments(activeOrderExists("mnt-7"), new OpenOrderReply.ActiveOrder(ORDER)),
                arguments(unidentifiedActiveOrder(), UNIDENTIFIED),
                arguments(StubReply.of(409, otherOrder.formatted("null")), UNIDENTIFIED),
                arguments(StubReply.of(409, otherOrder.formatted("7")), UNIDENTIFIED),
                arguments(StubReply.of(409, otherOrder.formatted("\"NOT VALID\"")), UNIDENTIFIED),
                arguments(
                        StubReply.of(400, activeOrderExists("mnt-7").body()),
                        new MaintenanceFailure.Refused("HTTP 400 /problems/active-order-exists")));
    }

    private static Stream<Arguments> searchReplies() {
        return Stream.of(
                arguments(found("mnt-7"), new ActiveOrderReply.OrderFound(ORDER)),
                arguments(found("mnt-7", "mnt-8"), new ActiveOrderReply.OrderFound(ORDER)),
                arguments(found(), new ActiveOrderReply.NoActiveOrder()),
                arguments(StubReply.of(200, "{\"items\": [{\"maintenanceOrderId\": \"NOT VALID\"}]}"), UNREADABLE),
                arguments(StubReply.of(200, "{\"items\": null}"), UNREADABLE),
                arguments(StubReply.of(201, found("mnt-7").body()), UNREADABLE));
    }

    /** Fallos que significan lo mismo en las dos llamadas. */
    private static Stream<Arguments> failures() {
        return Stream.of(
                arguments(StubReply.of(200, ""), UNREADABLE),
                arguments(StubReply.of(200, "<html></html>"), UNREADABLE),
                arguments(StubReply.of(204, ""), UNREADABLE),
                arguments(StubReply.of(302, ""), UNREADABLE),
                arguments(StubReply.of(399, ""), UNREADABLE),
                arguments(problem(400, "/problems/validation"), refused("HTTP 400 /problems/validation")),
                arguments(problem(401, "/problems/unauthorized"), refused("HTTP 401 /problems/unauthorized")),
                arguments(problem(403, "/problems/forbidden"), refused("HTTP 403 /problems/forbidden")),
                arguments(StubReply.of(404, "Private body"), refused("HTTP 404")),
                arguments(StubReply.of(422, "{\"type\": \"private words\"}"), refused("HTTP 422")),
                arguments(StubReply.of(408, ""), new MaintenanceFailure.Unreachable()),
                arguments(
                        problem(409, "/problems/idempotency-key-reused"),
                        refused("HTTP 409 /problems/idempotency-key-reused")),
                arguments(StubReply.of(409, "Private body"), UNREADABLE),
                arguments(StubReply.of(409, "{\"type\": \"\"}"), UNREADABLE),
                arguments(StubReply.of(409, "{\"existingOrderId\": \"mnt-7\"}"), UNREADABLE),
                arguments(StubReply.of(429, ""), new MaintenanceFailure.Overloaded()),
                arguments(StubReply.of(499, ""), refused("HTTP 499")),
                arguments(StubReply.of(500, ""), new MaintenanceFailure.ServerFailure()),
                arguments(StubReply.of(503, ""), new MaintenanceFailure.ServerFailure()));
    }

    private static MaintenanceFailure refused(String detail) {
        return new MaintenanceFailure.Refused(detail);
    }
}
