package com.urbanmove.incidents.unit;

import com.urbanmove.incidents.architecture.model.incident.MaintenanceOrderRequest;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.ports.out.maintenance.ActiveOrderReply;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceOrders;
import com.urbanmove.incidents.architecture.ports.out.maintenance.OpenOrderReply;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** `maintenance` de prueba: una orden por clave de idempotencia, salvo que el test prepare otra respuesta. */
public class FakeMaintenance implements MaintenanceOrders {

    private final Map<UUID, MaintenanceOrderId> ordersByKey = new HashMap<>();
    private final Deque<OpenOrderReply> preparedReplies = new ArrayDeque<>();
    private final List<MaintenanceOrderRequest> requests = new ArrayList<>();
    private final List<UUID> correlationIds = new ArrayList<>();
    private ActiveOrderReply activeOrder = new ActiveOrderReply.NoActiveOrder();
    private Runnable beforeReplying = () -> { };

    public void replyWith(OpenOrderReply... replies) {
        preparedReplies.addAll(List.of(replies));
    }

    void findActiveWith(ActiveOrderReply reply) {
        activeOrder = reply;
    }

    /** Ejecuta la acción una sola vez, con la orden ya creada y antes de responder. */
    public void beforeReplying(Runnable action) {
        beforeReplying = action;
    }

    public List<MaintenanceOrderRequest> requests() {
        return requests;
    }

    List<UUID> correlationIds() {
        return correlationIds;
    }

    public int createdOrders() {
        return ordersByKey.size();
    }

    @Override
    public synchronized OpenOrderReply open(MaintenanceOrderRequest request, UUID correlationId) {
        requests.add(request);
        correlationIds.add(correlationId);
        OpenOrderReply reply = preparedReplies.isEmpty() ? openOnce(request) : preparedReplies.poll();
        Runnable action = beforeReplying;
        beforeReplying = () -> { };
        action.run();
        return reply;
    }

    @Override
    public ActiveOrderReply findActive(VehicleId vehicleId, UUID correlationId) {
        correlationIds.add(correlationId);
        return activeOrder;
    }

    private OpenOrderReply openOnce(MaintenanceOrderRequest request) {
        return new OpenOrderReply.OrderOpened(ordersByKey.computeIfAbsent(
                request.idempotencyKey(), key -> new MaintenanceOrderId("mnt-" + (ordersByKey.size() + 1))));
    }
}
