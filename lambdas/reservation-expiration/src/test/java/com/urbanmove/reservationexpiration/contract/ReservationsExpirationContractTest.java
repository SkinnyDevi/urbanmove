package com.urbanmove.reservationexpiration.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.urbanmove.reservationexpiration.architecture.model.expiration.BatchSize;
import com.urbanmove.reservationexpiration.architecture.ports.out.reservations.ReservationsExpirationClient.CallOutcome;
import com.urbanmove.reservationexpiration.infrastructure.config.LambdaConfig;
import com.urbanmove.reservationexpiration.infrastructure.http.RetryPolicy;
import com.urbanmove.reservationexpiration.infrastructure.out.reservations.HttpReservationsExpirationClient;
import com.urbanmove.reservationexpiration.infrastructure.security.ServiceTokenIssuer;
import com.urbanmove.reservationexpiration.integration.FakeReservations;
import com.urbanmove.reservationexpiration.integration.FakeReservations.Reply;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Pruebas de contrato contra docs/contracts/openapi/reservations.yaml (POST /reservations/expirations). */
final class ReservationsExpirationContractTest {

    private static final String SECRET = "test-only-secret-with-at-least-32-bytes!!";
    private static final Path CONTRACTS = findContracts();
    private static final SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12,
            builder -> builder
                    .schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build())
                    .resourceLoaders(loaders -> loaders.resources(ReservationsExpirationContractTest::read)));

    private static Path findContracts() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            if (Files.isDirectory(dir.resolve("docs/contracts/openapi"))) {
                return dir.resolve("docs/contracts").normalize();
            }
        }
        throw new IllegalStateException("docs/contracts not found");
    }

    private static String read(String iri) {
        try {
            Path file = Path.of(URI.create(iri)).toAbsolutePath().normalize();
            return file.startsWith(CONTRACTS) && Files.isRegularFile(file) ? Files.readString(file) : null;
        } catch (IllegalArgumentException | IOException e) {
            return null;
        }
    }

    private static Operation expireReservationsOperation() {
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setResolveFully(true);
        OpenAPI api = new OpenAPIV3Parser()
                .readLocation(CONTRACTS.resolve("openapi/reservations.yaml").toUri().toString(), null, options)
                .getOpenAPI();
        return api.getPaths().get("/reservations/expirations").getPost();
    }

    @Test
    void requestSentByClientConformsToExpireReservationsRequestSchema() throws Exception {
        Operation operation = expireReservationsOperation();
        Schema requestSchema = REGISTRY.getSchema(Json31.mapper().valueToTree(
                operation.getRequestBody().getContent().get("application/json").getSchema()));

        try (FakeReservations reservations = new FakeReservations()) {
            HttpReservationsExpirationClient client = new HttpReservationsExpirationClient(
                    HttpClient.newHttpClient(),
                    reservations.url(),
                    Duration.ofSeconds(1),
                    new ServiceTokenIssuer(SECRET, LambdaConfig.SERVICE_SUBJECT, Clock.systemUTC()),
                    RetryPolicy.withRandomJitter(1),
                    new ObjectMapper(),
                    wait -> {});

            CallOutcome outcome = client.expireBatch(UUID.randomUUID(), BatchSize.DEFAULT);
            assertInstanceOf(CallOutcome.Succeeded.class, outcome);

            String body = reservations.received().get(0).body();
            var errors = requestSchema.validate(Json31.mapper().readTree(body));
            assertTrue(errors.isEmpty(), "ExpireReservationsRequest violation: " + errors + "\n" + body);
        }
    }

    @Test
    void official200ExamplesConformToExpirationBatchResultAndAreParsedByClient() throws Exception {
        Operation operation = expireReservationsOperation();
        var mediaType = operation.getResponses().get("200").getContent().get("application/json");
        Schema responseSchema = REGISTRY.getSchema(Json31.mapper().valueToTree(mediaType.getSchema()));
        Map<String, Example> examples = mediaType.getExamples();
        assertFalse(examples.isEmpty(), "reservations.yaml must define 200 examples for POST /reservations/expirations");

        for (Map.Entry<String, Example> entry : examples.entrySet()) {
            JsonNode exampleNode = Json31.mapper().valueToTree(entry.getValue().getValue());
            var errors = responseSchema.validate(exampleNode);
            assertTrue(errors.isEmpty(), "Example " + entry.getKey() + " violates ExpirationBatchResult: " + errors);

            String exampleJson = Json31.mapper().writeValueAsString(exampleNode);
            try (FakeReservations reservations = new FakeReservations()) {
                reservations.always(Reply.of(200, exampleJson));
                HttpReservationsExpirationClient client = new HttpReservationsExpirationClient(
                        HttpClient.newHttpClient(),
                        reservations.url(),
                        Duration.ofSeconds(1),
                        new ServiceTokenIssuer(SECRET, LambdaConfig.SERVICE_SUBJECT, Clock.systemUTC()),
                        RetryPolicy.withRandomJitter(1),
                        new ObjectMapper(),
                        wait -> {});

                CallOutcome outcome = client.expireBatch(UUID.randomUUID(), BatchSize.DEFAULT);
                CallOutcome.Succeeded succeeded = assertInstanceOf(CallOutcome.Succeeded.class, outcome);
                assertEquals(exampleNode.get("expiredCount").asInt(), succeeded.batch().expiredCount());
                assertEquals(exampleNode.get("hasMore").asBoolean(), succeeded.batch().hasMore());
                assertEquals(Instant.parse(exampleNode.get("processedAt").asText()), succeeded.batch().processedAt());
            }
        }
    }

    @Test
    void multiItemBatchWithHasMoreTrueConformsToContractAndIsParsed() throws Exception {
        Operation operation = expireReservationsOperation();
        Schema responseSchema = REGISTRY.getSchema(Json31.mapper().valueToTree(
                operation.getResponses().get("200").getContent().get("application/json").getSchema()));
        String payload = "{\"expiredCount\":2,\"reservationIds\":[\"res-0125\",\"res-0126\"],"
                + "\"hasMore\":true,\"processedAt\":\"2026-11-15T18:15:00.000Z\"}";

        var errors = responseSchema.validate(Json31.mapper().readTree(payload));
        assertTrue(errors.isEmpty(), "ExpirationBatchResult violation: " + errors);

        try (FakeReservations reservations = new FakeReservations()) {
            reservations.always(Reply.of(200, payload));
            HttpReservationsExpirationClient client = new HttpReservationsExpirationClient(
                    HttpClient.newHttpClient(),
                    reservations.url(),
                    Duration.ofSeconds(1),
                    new ServiceTokenIssuer(SECRET, LambdaConfig.SERVICE_SUBJECT, Clock.systemUTC()),
                    RetryPolicy.withRandomJitter(1),
                    new ObjectMapper(),
                    wait -> {});

            CallOutcome outcome = client.expireBatch(UUID.randomUUID(), BatchSize.DEFAULT);
            CallOutcome.Succeeded succeeded = assertInstanceOf(CallOutcome.Succeeded.class, outcome);
            assertEquals(2, succeeded.batch().expiredCount());
            assertEquals(List.of("res-0125", "res-0126"), succeeded.batch().reservationIds());
            assertTrue(succeeded.batch().hasMore());
        }
    }
}
