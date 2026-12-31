package com.urbanmove.incidents.infrastructure.http;

import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import com.urbanmove.incidents.infrastructure.http.CurrentRequest.RequestContext;
import com.urbanmove.incidents.infrastructure.in.http.ApiScenario;
import com.urbanmove.incidents.infrastructure.in.http.Call;
import com.urbanmove.incidents.infrastructure.in.http.Call.Operations;
import com.urbanmove.incidents.infrastructure.in.http.Tokens;
import io.javalin.http.Context;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.lang.reflect.Proxy;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;

/** El correlationId de cada petición, de la cabecera a los logs, sin que quede nada de ella en su hilo. */
class CorrelationTest {

    /** El hilo queda limpio aunque la excepción atraviese también el servidor de la API. */
    @Test
    void anExceptionThatNobodyHandlesLeavesTheThreadClean() {
        CurrentRequest currentRequest = new CurrentRequest();
        FilterChain broken = (request, response) -> {
            currentRequest.begin(new RequestContext("Bearer user-token", CORRELATION_ID));
            assertNotNull(MDC.get("correlationId"));
            throw new ServletException("broken");
        };
        CorrelationFilter filter = new CorrelationFilter(currentRequest);
        ServletException thrown = assertThrows(ServletException.class, () -> filter.doFilter(
                emptyOf(HttpServletRequest.class), emptyOf(HttpServletResponse.class), broken));
        assertEquals("broken", thrown.getMessage());
        assertThrows(IllegalStateException.class, currentRequest::get);
        assertNull(MDC.get("correlationId"));
    }

    /** Sin cabeceras ni atributos, y sin guardar nada. */
    private static <T> T emptyOf(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(
                type.getClassLoader(), new Class<?>[] {type}, (proxy, method, arguments) -> null));
    }

    /** El correlationId de una petición, en todas sus respuestas y en lo que hace. */
    @Nested
    class Header extends ApiScenario {

        private static Stream<Call> callsWithAnyAnswer() {
            return Stream.of(
                    Call.get("/health"),
                    Operations.GET,
                    Operations.GET.as(TECHNICIAN_TOKEN),
                    Operations.RETRY_RELAY.as(USER_TOKEN),
                    Operations.INVALID.getFirst().as(USER_TOKEN),
                    Call.get("/unknown"),
                    Call.post("/health", ""));
        }

        @ParameterizedTest
        @MethodSource("callsWithAnyAnswer")
        void theReceivedOneIsReturnedInEveryAnswer(Call call) {
            assertEquals(CORRELATION_ID, correlationIdOf(call.with("X-Correlation-Id", CORRELATION_ID.toString())));
            String upperCase = CORRELATION_ID.toString().toUpperCase(Locale.ROOT);
            assertEquals(CORRELATION_ID, correlationIdOf(call.with("X-Correlation-Id", upperCase)));
        }

        @ParameterizedTest
        @MethodSource("callsWithAnyAnswer")
        void aNewOneIsGeneratedForEachRequestWithoutIt(Call call) {
            assertNotEquals(correlationIdOf(call), correlationIdOf(call));
        }

        @ParameterizedTest
        @ValueSource(strings = {
            "x", "1-2-3-4-5", "7f3c2a104b5e4c8d9a1f2e6b7c8d9e01", "7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e0",
            "7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e011", "gf3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01"
        })
        void aMalformedOneIsReplaced(String malformed) {
            Call call = Operations.GET.with("X-Correlation-Id", malformed);
            assertNotEquals(correlationIdOf(call), correlationIdOf(call));
        }

        @Test
        void theOneOfTheResponseIsTheOneOfTheLogsAndOfTheCommand() {
            List<String> inLogs = new CopyOnWriteArrayList<>();
            useCases.run(input -> {
                inLogs.add(MDC.get("correlationId"));
                return new ReportIncident.Outcome.AvailabilityUnavailable();
            });
            UUID returned = correlationIdOf(Operations.REPORT.as(USER_TOKEN));
            assertEquals(List.of(returned.toString()), inLogs);
            assertEquals(returned, ((ReportIncident.Command) useCases.received().getFirst()).correlationId());
        }

        private UUID correlationIdOf(Call call) {
            HttpResponse<String> response = send(call);
            List<String> values = response.headers().allValues("X-Correlation-Id");
            assertEquals(1, values.size());
            assertEquals(values.getFirst(), UUID.fromString(values.getFirst()).toString());
            return UUID.fromString(values.getFirst());
        }
    }

    /** Cada petición ve solo su usuario y su correlationId, y no deja nada en el hilo que la atendió. */
    @Nested
    class RequestIsolation extends ApiScenario {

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
}
