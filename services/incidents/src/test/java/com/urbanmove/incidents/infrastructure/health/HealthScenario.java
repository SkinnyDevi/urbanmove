package com.urbanmove.incidents.infrastructure.health;

import static com.urbanmove.incidents.contract.ServiceContract.INCIDENTS;

import ch.qos.logback.classic.spi.ILoggingEvent;
import com.urbanmove.incidents.CapturedLogs;
import com.urbanmove.incidents.api.ApiScenario;
import com.urbanmove.incidents.api.Call;
import com.urbanmove.incidents.infrastructure.http.ServiceUrl;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import io.javalin.http.Context;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.AutoClose;

/** `/health` real por HTTP con las dependencias que ponga cada test. */
abstract class HealthScenario extends ApiScenario {

    @AutoClose
    final CapturedLogs logs = CapturedLogs.of(HealthHandler.class.getPackage());

    @AutoClose
    private final TimedHttpClient http = new TimedHttpClient(TimedHttpClient.MAX_TIMEOUT);

    private volatile HealthHandler handler = new HealthHandler("incidents-service", List.of());

    @Override
    protected final void checkHealth(Context ctx) {
        try {
            handler.handle(ctx);
        } catch (InterruptedException stopped) {
            throw new IllegalStateException(stopped);
        }
    }

    /** Respuesta de `/health`, ya validada contra el contrato. */
    final HttpResponse<String> healthWith(DependencyCheck... checks) {
        handler = new HealthHandler("incidents-service", List.of(checks));
        HttpResponse<String> response = send(Call.get("/health"));
        INCIDENTS.assertDeclares("GET", "/health", response);
        return response;
    }

    final DependencyCheck service(String name, ServiceUrl url) {
        return new ServiceCheck(name, http, url);
    }

    static String reasonOf(ILoggingEvent event) {
        return CapturedLogs.fieldsOf(event).get("dependency") + ": " + CapturedLogs.fieldsOf(event).get("reason");
    }
}
