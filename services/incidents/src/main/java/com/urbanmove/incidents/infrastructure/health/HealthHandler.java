package com.urbanmove.incidents.infrastructure.health;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.incidents.infrastructure.http.CorrelationFilter;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpStatus;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** `GET /health`: 503 solo si falla una dependencia crítica. */
public final class HealthHandler implements Handler {

    private static final Logger log = LoggerFactory.getLogger(HealthHandler.class);
    private static final Duration LIMIT = Duration.ofSeconds(2);

    private final String service;
    private final ParallelProbes probes;

    public HealthHandler(String service, List<DependencyCheck> checks) {
        this.service = Objects.requireNonNull(service, "service");
        this.probes = new ParallelProbes(List.copyOf(checks), LIMIT);
    }

    @Override
    public void handle(Context ctx) throws InterruptedException {
        List<CheckedDependency> dependencies = probes.run(CorrelationFilter.correlationIdOf(ctx.req()));
        dependencies.forEach(HealthHandler::logIfDown);
        boolean blocked = dependencies.stream().anyMatch(CheckedDependency::isBlocking);
        ctx.status(blocked ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.OK)
                .contentType("application/json")
                .result(bodyOf(dependencies, blocked).toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void logIfDown(CheckedDependency dependency) {
        switch (dependency.result()) {
            case ProbeResult.Up ignored -> { }
            case ProbeResult.Down(var reason) -> log.atWarn()
                    .addKeyValue("dependency", dependency.check().name())
                    .addKeyValue("reason", reason)
                    .log("Dependency is down");
        }
    }

    private ObjectNode bodyOf(List<CheckedDependency> dependencies, boolean blocked) {
        ObjectNode body = JsonNodeFactory.instance.objectNode()
                .put("status", nameOf(!blocked))
                .put("service", service);
        ObjectNode checks = body.putObject("checks");
        for (CheckedDependency dependency : dependencies) {
            checks.put(dependency.check().name(), nameOf(dependency.isUp()));
        }
        return body;
    }

    private static String nameOf(boolean up) {
        return up ? "UP" : "DOWN";
    }
}
