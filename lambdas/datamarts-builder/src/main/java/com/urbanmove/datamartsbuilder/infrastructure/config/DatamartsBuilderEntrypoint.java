package com.urbanmove.datamartsbuilder.infrastructure.config;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;

import java.util.Map;
import java.util.Objects;

/**
 * Punto de entrada AWS Lambda (runtime java21) con inicialización perezosa reutilizable en warm start.
 */
public final class DatamartsBuilderEntrypoint
        implements RequestHandler<Map<String, Object>, Map<String, Object>> {

    private static final class Shared {
        static final LambdaComponents INSTANCE =
                LambdaComponents.create(LambdaConfig.fromEnvironment(System.getenv()));
    }

    private final LambdaComponents components;

    public DatamartsBuilderEntrypoint() {
        this(Shared.INSTANCE);
    }

    public DatamartsBuilderEntrypoint(LambdaComponents components) {
        this.components = Objects.requireNonNull(components, "components");
    }

    @Override
    public Map<String, Object> handleRequest(Map<String, Object> event, Context context) {
        return components.handler().handleRequest(event, context);
    }
}
