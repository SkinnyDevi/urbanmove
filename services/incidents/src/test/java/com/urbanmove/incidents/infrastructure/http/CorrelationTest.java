package com.urbanmove.incidents.infrastructure.http;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.urbanmove.incidents.api.ApiScenario;
import com.urbanmove.incidents.api.Call;
import com.urbanmove.incidents.api.Operations;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;

/** El correlationId de una petición, en todas sus respuestas y en lo que hace. */
class CorrelationTest extends ApiScenario {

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
