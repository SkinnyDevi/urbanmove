package com.urbanmove.analytics.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** Validador de respuestas HTTP reales contra `docs/contracts/openapi/analytics.yaml`. */
final class Contracts {

    private static final Path CONTRACTS = findContracts();

    private static final SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12,
            builder -> builder
                    .schemaRegistryConfig(
                            SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build())
                    .resourceLoaders(loaders -> loaders.resources(Contracts::readContractFile)));

    private static OpenAPI analyticsApi;

    private Contracts() {
    }

    private static Path findContracts() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path candidate = dir.resolve("docs/contracts");
            if (Files.isDirectory(candidate.resolve("openapi"))) {
                return candidate.normalize();
            }
        }
        throw new IllegalStateException("docs/contracts not found");
    }

    private static String readContractFile(String iri) {
        try {
            Path file = Path.of(URI.create(iri)).toAbsolutePath().normalize();
            return file.startsWith(CONTRACTS) && Files.isRegularFile(file) ? Files.readString(file) : null;
        } catch (IllegalArgumentException | IOException e) {
            return null;
        }
    }

    private static synchronized OpenAPI analyticsApi() {
        if (analyticsApi == null) {
            ParseOptions options = new ParseOptions();
            options.setResolve(true);
            options.setResolveFully(true);
            SwaggerParseResult result = new OpenAPIV3Parser().readLocation(
                    CONTRACTS.resolve("openapi/analytics.yaml").toUri().toString(), null, options);
            assertTrue(
                    result.getMessages() == null || result.getMessages().isEmpty(),
                    "analytics.yaml: " + result.getMessages());
            analyticsApi = result.getOpenAPI();
        }
        return analyticsApi;
    }

    static List<com.networknt.schema.Error> validateBody(String method, String path, int statusCode, String jsonBody) {
        PathItem item = analyticsApi().getPaths().get(path);
        assertNotNull(item, "Contract does not declare path " + path);
        Operation operation = item.readOperationsMap().get(PathItem.HttpMethod.valueOf(method));
        assertNotNull(operation, "Contract does not declare " + method + " " + path);

        var declared = operation.getResponses().get(String.valueOf(statusCode));
        assertNotNull(declared, method + " " + path + ": contract does not declare status " + statusCode);

        MediaType media = declared.getContent().values().iterator().next();
        Schema schema = REGISTRY.getSchema(Json31.mapper().valueToTree(media.getSchema()));
        try {
            return schema.validate(Json31.mapper().readTree(jsonBody));
        } catch (IOException e) {
            fail("Invalid JSON: " + jsonBody);
            return List.of();
        }
    }

    static void assertResponseMatchesContract(String method, String path, HttpResponse<String> response) {
        PathItem item = analyticsApi().getPaths().get(path);
        assertNotNull(item, "Contract does not declare path " + path);
        Operation operation = item.readOperationsMap().get(PathItem.HttpMethod.valueOf(method));
        assertNotNull(operation, "Contract does not declare " + method + " " + path);

        String status = String.valueOf(response.statusCode());
        var declared = operation.getResponses().get(status);
        assertNotNull(
                declared,
                method + " " + path + ": contract does not declare status " + status + "\nbody: " + response.body());

        if (declared.getHeaders() != null && declared.getHeaders().containsKey("X-Correlation-Id")) {
            String correlation = response.headers().firstValue("X-Correlation-Id").orElse(null);
            assertNotNull(correlation, method + " " + path + " " + status + ": missing X-Correlation-Id header");
            UUID.fromString(correlation);
        }

        if (declared.getContent() == null || declared.getContent().isEmpty()) {
            assertEquals(
                    "",
                    response.body(),
                    method + " " + path + " " + status + ": expected empty body for response without content");
            return;
        }

        String contentType = response.headers().firstValue("Content-Type").orElse("").split(";")[0].trim();
        MediaType media = declared.getContent().get(contentType);
        assertNotNull(
                media,
                method + " " + path + " " + status + ": contract does not declare Content-Type '" + contentType + "'");

        Schema schema = REGISTRY.getSchema(Json31.mapper().valueToTree(media.getSchema()));
        try {
            List<com.networknt.schema.Error> errors = schema.validate(Json31.mapper().readTree(response.body()));
            assertTrue(
                    errors.isEmpty(),
                    method + " " + path + " " + status + " violates contract: " + errors + "\nbody: "
                            + response.body());
        } catch (IOException e) {
            fail("Response is not valid JSON: " + response.body());
        }
    }
}
