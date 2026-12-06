package com.urbanmove.history.contract;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ObjectNode;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;

import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.urbanmove.history.integration.HistoryTestSupport;

/** Comprueba que las respuestas reales del servicio cumplen docs/contracts/openapi/history.yaml. */
class HistoryOpenApiContractTest extends HistoryTestSupport {
    private static OpenAPI contract;
    private static SchemaRegistry registry;

    @BeforeAll
    static void loadContract() {
        Path file = null;
        for (Path dir = Path.of("").toAbsolutePath(); dir != null && file == null; dir = dir.getParent()) {
            Path candidate = dir.resolve("docs/contracts/openapi/history.yaml");
            if (Files.isRegularFile(candidate)) 
                file = candidate;        
        }
	
        assertNotNull(file, "history.yaml not found");
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setResolveFully(true);
        SwaggerParseResult result = new OpenAPIV3Parser().readLocation(file.toUri().toString(), null, options);
        assertTrue(result.getMessages() == null || result.getMessages().isEmpty(), "history.yaml: " + result.getMessages());
        contract = result.getOpenAPI();
        registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                builder -> builder.schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
    }

    private static void assertMatchesContract(String path, HttpResponse<String> response) throws IOException {
        String status = String.valueOf(response.statusCode());
        var declared = contract.getPaths().get(path).getGet().getResponses().get(status);
        assertNotNull(declared, path + ": el contrato no declara la respuesta " + status + "\nbody: " + response.body());

        String contentType = response.headers().firstValue("Content-Type").orElse("").split(";")[0].trim();
        MediaType media = declared.getContent().get(contentType);
        assertNotNull(media, path + " " + status + ": el contrato no declara " + contentType);
		
        Schema schema = registry.getSchema(Json31.mapper().valueToTree(media.getSchema()));
        List<com.networknt.schema.Error> errors = schema.validate(Json31.mapper().readTree(response.body()));
        assertTrue(errors.isEmpty(), path + " " + status + " no cumple el contrato: " + errors + "\nbody: " + response.body());
    }

    @Test
    void successfulResponsesMatchTheContract() throws IOException {
        String vehicleId = newVehicle();
        String userId = newUser();
        Instant base = Instant.now();

        ObjectNode reserved = example("VehicleReserved", vehicleId, userId, base.minusSeconds(30), UUID.randomUUID());
        ObjectNode retired = example("VehicleRetired", vehicleId, null, base.minusSeconds(20), UUID.randomUUID());
        ObjectNode relocationCreated = example("RelocationOrderCreated", null, null, base.minusSeconds(10), UUID.randomUUID());
        publish(reserved);
        publish(retired);
        publish(relocationCreated);

        awaitVehicleEvents(vehicleId, 2);
        awaitUserEvents(userId, 1);
        awaitEventInGlobalHistory(relocationCreated.get("eventId").asText());

        String staff = token("usr-staff", "maintenance");
        String admin = token("usr-admin", "admin");

        assertMatchesContract("/health", get("/health", null));
        assertMatchesContract("/history/events", get("/history/events?limit=10", staff));
        assertMatchesContract("/history/vehicles/{vehicleId}", get("/history/vehicles/" + vehicleId, staff));
        assertMatchesContract("/history/users/{userId}", get("/history/users/" + userId, token(userId, "user")));
        assertMatchesContract("/history/users/{userId}", get("/history/users/" + userId, admin));
    }

    @Test
    void errorsMatchTheContract() throws IOException {
        String staff = token("usr-staff", "maintenance");
        String user = token("usr-contract-01", "user");

        assertMatchesContract("/history/events", get("/history/events", null));
        assertMatchesContract("/history/vehicles/{vehicleId}", get("/history/vehicles/veh-0001", null));
        assertMatchesContract("/history/users/{userId}", get("/history/users/usr-contract-01", null));

        assertMatchesContract("/history/events", get("/history/events", user));
        assertMatchesContract("/history/vehicles/{vehicleId}", get("/history/vehicles/veh-0001", user));
        assertMatchesContract("/history/users/{userId}", get("/history/users/usr-other-99", user));
        assertMatchesContract("/history/users/{userId}", get("/history/users/usr-contract-01", staff));

        assertMatchesContract("/history/events", get("/history/events?limit=0", staff));
        assertMatchesContract("/history/events", get("/history/events?eventType=INVALID", staff));
        assertMatchesContract("/history/events",
                get("/history/events?from=2026-11-16T10:00:00Z&to=2026-11-15T10:00:00Z", staff));
        assertMatchesContract("/history/events", get("/history/events?cursor=not-valid-base64!", staff));
        assertMatchesContract("/history/vehicles/{vehicleId}", get("/history/vehicles/INVALID_ID", staff));
        assertMatchesContract("/history/users/{userId}", get("/history/users/INVALID_USER", token("usr-admin", "admin")));

        assertMatchesContract("/history/vehicles/{vehicleId}", get("/history/vehicles/veh-does-not-exist", staff));
        assertMatchesContract("/history/users/{userId}", get("/history/users/usr-does-not-exist", token("usr-admin", "admin")));
    }
}
