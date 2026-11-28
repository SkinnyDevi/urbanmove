package com.urbanmove.telemetrysim.contract;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.urbanmove.telemetrysim.infrastructure.FakeTelemetry;
import com.urbanmove.telemetrysim.infrastructure.http.HttpCaller;
import com.urbanmove.telemetrysim.infrastructure.http.HttpTelemetrySink;
import com.urbanmove.telemetrysim.infrastructure.http.ServiceToken;
import com.urbanmove.telemetrysim.domain.Location;
import com.urbanmove.telemetrysim.domain.Reading;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** El cuerpo que envía el simulador cumple el contrato de POST /telemetry/readings. */
class ReadingsContractTest {

    private static Path contracts() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            if (Files.isDirectory(dir.resolve("docs/contracts/openapi"))) {
                return dir.resolve("docs/contracts");
            }
        }
        throw new IllegalStateException("docs/contracts not found");
    }

    @Test
    void theBodyMatchesTheTelemetryContract() throws Exception {
        Path contracts = contracts();
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setResolveFully(true);
        var api = new OpenAPIV3Parser().readLocation(contracts.resolve("openapi/telemetry.yaml").toUri().toString(),
                null, options).getOpenAPI();
        var schemaNode = Json31.mapper().valueToTree(api.getPaths().get("/telemetry/readings").getPost()
                .getRequestBody().getContent().get("application/json").getSchema());
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12, builder -> builder
                .schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()))
                .getSchema(schemaNode);

        try (FakeTelemetry telemetry = new FakeTelemetry()) {
            new HttpTelemetrySink(new HttpCaller(HttpClient.newHttpClient(), Duration.ofSeconds(2),
                    new ServiceToken("test-only-secret-with-at-least-32-bytes!!", "svc", Clock.systemUTC()),
                    Duration.ofMillis(5)), telemetry.url(), new ObjectMapper())
                    .send(List.of(new Reading("veh-0042", Instant.parse("2026-11-20T10:00:00.123Z"), 12,
                            new Location(28.1, -15.4), 512.3)));

            String body = telemetry.requests().get(0).body();
            var errors = schema.validate(Json31.mapper().readTree(body));
            assertTrue(errors.isEmpty(), "no cumple el contrato: " + errors + "\n" + body);
        }
    }
}
