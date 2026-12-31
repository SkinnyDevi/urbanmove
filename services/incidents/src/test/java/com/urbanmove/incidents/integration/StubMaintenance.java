package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.contract.ServiceContract.MAINTENANCE;

import com.urbanmove.incidents.contract.MaintenanceReplies;
import com.urbanmove.incidents.infrastructure.http.ServiceUrl;
import com.urbanmove.incidents.infrastructure.http.StubServer;
import com.urbanmove.incidents.infrastructure.http.StubServer.ReceivedRequest;
import com.urbanmove.incidents.infrastructure.http.StubServer.StubReply;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/** `maintenance` por HTTP, sano y con una orden por clave de idempotencia, salvo que el test prepare otra respuesta. */
final class StubMaintenance implements AutoCloseable {

    private final Map<String, String> ordersByKey = new ConcurrentHashMap<>();
    private final AtomicInteger lastOrder = new AtomicInteger();
    private final Queue<StubReply> preparedReplies = new ConcurrentLinkedQueue<>();
    private final Queue<Runnable> beforeReplies = new ConcurrentLinkedQueue<>();
    private final StubServer server = new StubServer(this::answer);

    ServiceUrl url() {
        return server.url();
    }

    void replyWith(StubReply... replies) {
        preparedReplies.addAll(List.of(replies));
    }

    /** Ejecuta la acción una sola vez, con la orden ya creada y antes de responder. */
    void beforeReplying(Runnable action) {
        beforeReplies.add(action);
    }

    int createdOrders() {
        return ordersByKey.size();
    }

    /** Peticiones de órdenes recibidas, después de comprobar que todas cumplen el contrato. */
    List<ReceivedRequest> requests() {
        List<ReceivedRequest> requests = server.requests().stream().filter(request -> !isHealth(request)).toList();
        requests.forEach(MAINTENANCE::assertAccepts);
        return requests;
    }

    List<String> usedKeys() {
        return requests().stream().flatMap(request -> request.header("Idempotency-Key").stream()).toList();
    }

    private StubReply answer(ReceivedRequest request) {
        return isHealth(request) ? StubReply.of(200, "{}") : answerOrder(request);
    }

    private static boolean isHealth(ReceivedRequest request) {
        return request.uri().getPath().equals("/health");
    }

    private StubReply answerOrder(ReceivedRequest request) {
        StubReply reply = preparedReplies.isEmpty() ? openOnce(request) : preparedReplies.remove();
        if (!beforeReplies.isEmpty()) {
            beforeReplies.remove().run();
        }
        return reply;
    }

    private StubReply openOnce(ReceivedRequest request) {
        String orderId = "mnt-" + lastOrder.incrementAndGet();
        String existing = ordersByKey.putIfAbsent(request.header("Idempotency-Key").getFirst(), orderId);
        return existing == null ? MaintenanceReplies.created(orderId) : MaintenanceReplies.replayed(existing);
    }

    @Override
    public void close() {
        server.close();
    }
}
