package com.urbanmove.incidents.infrastructure.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.urbanmove.incidents.api.ApiScenario;
import com.urbanmove.incidents.api.Call;
import com.urbanmove.incidents.api.Operations;
import com.urbanmove.incidents.api.Tokens;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import io.javalin.http.Context;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;

/** Cada petición ve solo su usuario y su correlationId, y no deja nada en el hilo que la atendió. */
class RequestIsolationTest extends ApiScenario {

    private static final int USERS = 10;

    private final Set<Thread> usedByUsers = ConcurrentHashMap.newKeySet();
    private final Set<Thread> reused = ConcurrentHashMap.newKeySet();

    @Override
    protected void checkHealth(Context ctx) {
        assertThrows(IllegalStateException.class, currentRequest::get);
        assertEquals(Map.of("correlationId", ctx.res().getHeader("X-Correlation-Id")), MDC.getCopyOfContextMap());
        if (usedByUsers.contains(Thread.currentThread())) {
            reused.add(Thread.currentThread());
        }
        ctx.result("clean");
    }

    @Test
    void simultaneousRequestsDoNotMixTheirUsers() throws Exception {
        CyclicBarrier everyoneIsInside = new CyclicBarrier(USERS);
        Map<UUID, RequestContext> seen = new ConcurrentHashMap<>();
        useCases.run(command -> {
            await(everyoneIsInside);
            seen.put(((ReportIncident.Command) command).correlationId(), currentRequest.get());
            assertEquals(((ReportIncident.Command) command).correlationId().toString(), MDC.get("correlationId"));
            await(everyoneIsInside);
            return new ReportIncident.Outcome.AvailabilityUnavailable();
        });
        Map<UUID, RequestContext> expected = new ConcurrentHashMap<>();
        List<Callable<Integer>> requests = new ArrayList<>();
        for (int user = 0; user < USERS; user++) {
            String token = Tokens.of("usr-" + user, "user");
            UUID correlationId = UUID.randomUUID();
            expected.put(correlationId, new RequestContext("Bearer " + token, correlationId));
            Call call = Operations.REPORT.as(token).with("X-Correlation-Id", correlationId.toString());
            requests.add(() -> send(call).statusCode());
        }
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Future<Integer> status : executor.invokeAll(requests)) {
                assertEquals(503, status.get());
            }
        }
        assertEquals(expected, seen);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aReusedThreadKeepsNothingOfItsPreviousUser(boolean failing) {
        useCases.run(command -> {
            usedByUsers.add(Thread.currentThread());
            if (failing) {
                throw new IllegalStateException("unexpected");
            }
            return new ReportIncident.Outcome.AvailabilityUnavailable();
        });
        for (int attempt = 0; reused.isEmpty() && attempt < 1_000; attempt++) {
            assertEquals(failing ? 500 : 503, send(Operations.REPORT.as(USER_TOKEN)).statusCode());
            assertEquals("clean", send(Call.get("/health")).body());
        }
        assertFalse(reused.isEmpty(), "No thread was reused");
    }

    @Test
    void outsideARequestThereIsNoUser() {
        assertThrows(IllegalStateException.class, currentRequest::get);
        assertNull(MDC.get("correlationId"));
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(20, TimeUnit.SECONDS);
        } catch (Exception failure) {
            throw new IllegalStateException("Not every request arrived", failure);
        }
    }
}
