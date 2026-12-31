package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.infrastructure.http.CorrelationFilter;
import com.urbanmove.incidents.infrastructure.http.CorrelationHeader;
import com.urbanmove.incidents.infrastructure.http.CurrentRequest;
import com.urbanmove.incidents.infrastructure.in.http.answer.ApiProblem;
import io.javalin.Javalin;
import io.javalin.config.JavalinConfig;
import io.javalin.http.HttpStatus;
import io.javalin.util.JavalinException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.eclipse.jetty.ee10.servlet.FilterHolder;
import org.eclipse.jetty.ee10.servlet.FilterMapping;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.handler.GracefulHandler;
import org.eclipse.jetty.util.Callback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Servidor HTTP que, al cerrarse, deja terminar las peticiones que ya está atendiendo. */
public final class IncidentsHttpServer implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(IncidentsHttpServer.class);

    private static final String EVERY_SERVLET = "*";

    private final Javalin javalin;

    private IncidentsHttpServer(Javalin javalin) {
        this.javalin = Objects.requireNonNull(javalin, "javalin");
    }

    /** `closingWait` es lo que se espera al cerrar a las peticiones en curso antes de interrumpirlas. */
    public static IncidentsHttpServer start(
            int port, IncidentsHttpApi api, CurrentRequest currentRequest, Duration closingWait) {
        Javalin javalin = Javalin.create(config -> {
            configureProtocol(config);
            configureJetty(config, currentRequest, closingWait);
            api.registerIn(config.routes);
        });
        return new IncidentsHttpServer(javalin.start(port));
    }

    public int port() {
        return javalin.port();
    }

    /** No acepta más peticiones y espera a las que están en curso. */
    @Override
    public void close() {
        try {
            javalin.stop();
        } catch (JavalinException unfinished) {
            log.atWarn().setCause(unfinished).log("HTTP requests interrupted because they did not finish in time");
        }
    }

    private static void configureProtocol(JavalinConfig config) {
        config.startup.showJavalinBanner = false;
        config.startup.startupWatcherEnabled = false;
        config.startup.showOldJavalinVersionWarning = false;
        config.http.prefer405over404 = true;
    }

    private static void configureJetty(JavalinConfig config, CurrentRequest currentRequest, Duration closingWait) {
        config.jetty.modifyServletContextHandler(context -> filterEveryRequest(context, currentRequest));
        config.jetty.modifyServer(server -> finishRequestsWhenStopping(server, closingWait));
    }

    private static void filterEveryRequest(ServletContextHandler context, CurrentRequest currentRequest) {
        FilterHolder filter = new FilterHolder(new CorrelationFilter(currentRequest));
        FilterMapping mapping = new FilterMapping();
        mapping.setFilterName(filter.getName());
        mapping.setServletName(EVERY_SERVLET);
        context.getServletHandler().addFilter(filter, mapping);
    }

    /** Sin `GracefulHandler` ni tiempo de parada, Jetty corta las peticiones en curso. */
    private static void finishRequestsWhenStopping(Server server, Duration closingWait) {
        server.setStopTimeout(closingWait.toMillis());
        server.insertHandler(new GracefulHandler());
        server.setErrorHandler(new ServerErrorHandler());
    }

    /** Contesta lo que Jetty rechaza antes de llegar a la API: peticiones ilegibles o durante el apagado. */
    private record ServerErrorHandler() implements Request.Handler {

        @Override
        public boolean handle(Request request, Response response, Callback callback) {
            UUID correlationId = new CorrelationHeader(
                    Optional.ofNullable(request.getHeaders().get(CorrelationHeader.NAME))).validOrNew();
            ApiProblem problem = ApiProblem.protocol(HttpStatus.forStatus(response.getStatus()));
            byte[] body = problem.toJson(pathOf(request), correlationId)
                    .toString()
                    .getBytes(StandardCharsets.UTF_8);
            response.getHeaders().put(HttpHeader.CONTENT_TYPE, ApiProblem.CONTENT_TYPE);
            response.getHeaders().put(CorrelationHeader.NAME, correlationId.toString());
            response.write(true, ByteBuffer.wrap(body), callback);
            return true;
        }

        private static Optional<String> pathOf(Request request) {
            try {
                return Optional.ofNullable(request.getHttpURI().getPath()).map(URI::create).map(URI::toString);
            } catch (IllegalArgumentException unreadable) {
                return Optional.empty();
            }
        }
    }
}
