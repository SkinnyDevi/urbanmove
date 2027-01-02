package com.urbanmove.relocationengine.infrastructure.config;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;

import java.util.Map;
import java.util.Objects;

/** AWS Lambda entrypoint (java25) reusing initialized infrastructure clients across warm starts (AGENTS.md §5.1). */
public final class RelocationEngineEntrypoint
        implements RequestHandler<Map<String, Object>, Map<String, Object>> {

    private static final class Shared {
        static final LambdaComponents INSTANCE =
                LambdaComponents.create(LambdaConfig.fromEnvironment(System.getenv()));
    }

    private final LambdaComponents components;

    public RelocationEngineEntrypoint() {
        this(Shared.INSTANCE);
    }

    public RelocationEngineEntrypoint(LambdaComponents components) {
        this.components = Objects.requireNonNull(components, "components");
    }

    @Override
    public Map<String, Object> handleRequest(Map<String, Object> event, Context context) {
        return components.handler().handleRequest(event, context);
    }
}
