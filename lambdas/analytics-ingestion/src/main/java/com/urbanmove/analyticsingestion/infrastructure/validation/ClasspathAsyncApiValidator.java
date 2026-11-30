package com.urbanmove.analyticsingestion.infrastructure.validation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import com.urbanmove.analyticsingestion.application.port.EventSchemaValidator;

/** Validador JSON Schema Draft 2020-12 que resuelve esquemas AsyncAPI empaquetados en el classpath. */
public final class ClasspathAsyncApiValidator implements EventSchemaValidator {
    private static final String ROOT = "<root>";
    private static final String SCHEMA_HOST = "urbanmove.local";
    private static final String RESOURCE_ROOT = "/contracts/asyncapi/schemas/";
    private static final String BASE_IRI = "https://" + SCHEMA_HOST + RESOURCE_ROOT;

    private final SchemaRegistry registry;
    private final Schema envelopeSchema;
    private final List<String> eventTypes;
    private final Map<String, Schema> messageSchemas = new ConcurrentHashMap<>();
    private final ObjectMapper mapper = new ObjectMapper();

    public ClasspathAsyncApiValidator() {
        SchemaRegistryConfig config = SchemaRegistryConfig.builder()
                .formatAssertionsEnabled(true)
                .build();
        this.registry = SchemaRegistry.withDefaultDialect(
                SpecificationVersion.DRAFT_2020_12,
                builder -> builder
                        .schemaRegistryConfig(config)
                        .resourceLoaders(loaders -> loaders.resources(ClasspathAsyncApiValidator::readResource)));
        this.envelopeSchema = loadSchema("envelope.schema.json");
        this.eventTypes = readEventTypes();
    }

    public List<String> knownEventTypes() {
        return eventTypes;
    }

    @Override
    public List<String> validate(JsonNode event) {
        Objects.requireNonNull(event, "event");
        List<String> envelopeErrors = format(envelopeSchema.validate(event));
        if (!envelopeErrors.isEmpty()) {
            return envelopeErrors;
        }
        String eventType = event.get("eventType").asText();
        Schema messageSchema = messageSchemas.computeIfAbsent(
                eventType,
                type -> loadSchema("messages/" + type + ".message.schema.json"));
        return format(messageSchema.validate(event));
    }

    private Schema loadSchema(String relativePath) {
        return registry.getSchema(SchemaLocation.of(BASE_IRI + relativePath));
    }

    private static String readResource(String iri) {
        try {
            URI uri = URI.create(iri);
            if (!SCHEMA_HOST.equals(uri.getHost())) {
                return null;
            }
            String path = uri.getPath();
            if (path == null || !path.startsWith(RESOURCE_ROOT) || path.contains("..")) {
                return null;
            }
            try (InputStream stream = ClasspathAsyncApiValidator.class.getResourceAsStream(path)) {
                return stream == null ? null : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IllegalArgumentException | IOException e) {
            return null;
        }
    }

    private List<String> readEventTypes() {
        String raw = readResource(BASE_IRI + "envelope.schema.json");
        if (raw == null) {
            throw new IllegalStateException("Bundled AsyncAPI schema not found at " + RESOURCE_ROOT + "envelope.schema.json");
        }
        try {
            JsonNode envelope = mapper.readTree(raw);
            List<String> types = new ArrayList<>();
            envelope.path("properties").path("eventType").path("enum").forEach(node -> types.add(node.asText()));
            return List.copyOf(types);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> format(List<com.networknt.schema.Error> errors) {
        return errors.stream()
                .map(error -> {
                    String where = error.getInstanceLocation().toString().replaceFirst("^/", "");
                    return (where.isEmpty() ? ROOT : where) + ": " + error.getMessage();
                })
                .sorted(Comparator.naturalOrder())
                .toList();
    }
}
