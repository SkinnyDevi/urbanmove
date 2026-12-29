package com.urbanmove.incidents.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.TextNode;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.urbanmove.incidents.infrastructure.http.StubServer.ReceivedRequest;
import com.urbanmove.incidents.infrastructure.http.StubServer.StubReply;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/** Contrato OpenAPI de un servicio: valida las peticiones que se le hacen y las respuestas que da. */
public record ServiceContract(OpenAPI api) {

    public static final ServiceContract MAINTENANCE = read("maintenance");
    public static final ServiceContract AVAILABILITY = read("availability");
    public static final ServiceContract INCIDENTS = read("incidents");

    private static ServiceContract read(String service) {
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setResolveFully(true);
        String location = contracts().resolve("openapi/" + service + ".yaml").toUri().toString();
        SwaggerParseResult result = new OpenAPIV3Parser().readLocation(location, null, options);
        assertEquals(List.of(), result.getMessages(), location);
        return new ServiceContract(result.getOpenAPI());
    }

    private static Path contracts() {
        for (Path folder = Path.of("").toAbsolutePath(); folder != null; folder = folder.getParent()) {
            if (Files.isDirectory(folder.resolve("docs/contracts"))) {
                return folder.resolve("docs/contracts");
            }
        }
        throw new IllegalStateException("docs/contracts not found");
    }

    public void assertAccepts(ReceivedRequest request) {
        new RequestCheck(operation(request.method(), pathOf(request)), request).run();
    }

    /** Comprueba una respuesta real contra las que declara la operación. */
    public void assertDeclares(String method, String path, HttpResponse<String> response) {
        String status = String.valueOf(response.statusCode());
        ApiResponse declared = operation(method, path).getResponses().get(status);
        assertNotNull(declared, method + " " + path + " does not declare " + status);
        new ResponseCheck(declared, response).run();
    }

    /** Respuestas declaradas, como `GET /incidents 200`. */
    public Set<String> responses() {
        Set<String> responses = new TreeSet<>();
        api.getPaths().forEach((path, item) -> item.readOperationsMap().forEach((method, operation) ->
                operation.getResponses().keySet().forEach(status ->
                        responses.add(method + " " + path + " " + status))));
        return responses;
    }

    /** Respuesta del contrato, con su tipo de contenido y sus cabeceras. */
    public StubReply reply(String method, String path, int status, String body) {
        var declared = operation(method, path).getResponses().get(String.valueOf(status));
        assertNotNull(declared, method + " " + path + " does not declare " + status);
        var content = declared.getContent().entrySet().iterator().next();
        JsonSchemas.assertValid("Response " + status, content.getValue().getSchema(), json(body));
        return new StubReply(
                status,
                Map.of("Content-Type", content.getKey(), "X-Correlation-Id", UUID.randomUUID().toString()),
                body);
    }

    private Operation operation(String method, String path) {
        PathItem item = api.getPaths().get(path);
        assertNotNull(item, "The contract has no path " + path);
        Operation operation = item.readOperationsMap().get(PathItem.HttpMethod.valueOf(method));
        assertNotNull(operation, "The contract has no " + method + " " + path);
        return operation;
    }

    private String pathOf(ReceivedRequest request) {
        return api.getPaths().keySet().stream()
                .filter(path -> request.uri().getPath().matches(path.replaceAll("\\{\\w+}", "[^/]+")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("The contract has no path for " + request.uri()));
    }

    private static JsonNode json(String text) {
        try {
            return Json31.mapper().readTree(text);
        } catch (JsonProcessingException malformed) {
            throw new AssertionError("Not a JSON document: " + text, malformed);
        }
    }

    /** Comprueba una petición recibida contra la operación del contrato a la que va dirigida. */
    private record RequestCheck(Operation operation, ReceivedRequest request) {

        void run() {
            assertEquals(1, request.header("Authorization").size(), "Authorization");
            assertTrue(request.header("Authorization").getFirst().startsWith("Bearer "), "Bearer token");
            assertTrue(
                    parameters("query").keySet().containsAll(query().keySet()),
                    "Undeclared query in " + request.uri());
            parameters("query").forEach((name, parameter) -> check(parameter, Optional.ofNullable(query().get(name))));
            parameters("header").forEach((name, parameter) ->
                    check(parameter, request.header(name).stream().findFirst()));
            checkBody();
        }

        private void checkBody() {
            if (operation.getRequestBody() == null) {
                assertEquals("", request.body());
                return;
            }
            assertEquals(List.of("application/json"), request.header("Content-Type"));
            JsonSchemas.assertValid(
                    "Request body",
                    operation.getRequestBody().getContent().get("application/json").getSchema(),
                    json(request.body()));
        }

        private static void check(Parameter parameter, Optional<String> value) {
            assertTrue(value.isPresent() || !parameter.getRequired(), parameter.getName() + " is required");
            value.ifPresent(text ->
                    JsonSchemas.assertValid(parameter.getName(), parameter.getSchema(), valueOf(parameter, text)));
        }

        private static JsonNode valueOf(Parameter parameter, String text) {
            if (parameter.getSchema().getItems() == null) {
                return TextNode.valueOf(text);
            }
            ArrayNode values = JsonNodeFactory.instance.arrayNode();
            List.of(text.split(",")).forEach(values::add);
            return values;
        }

        private Map<String, Parameter> parameters(String location) {
            return operation.getParameters().stream()
                    .filter(parameter -> parameter.getIn().equals(location))
                    .collect(Collectors.toMap(Parameter::getName, parameter -> parameter));
        }

        private Map<String, String> query() {
            Map<String, String> query = new HashMap<>();
            for (String pair : Optional.ofNullable(request.uri().getQuery()).orElse("").split("&")) {
                if (!pair.isEmpty()) {
                    query.put(pair.split("=")[0], pair.split("=")[1]);
                }
            }
            return query;
        }
    }

    /** Comprueba cabeceras, tipo de contenido y cuerpo de una respuesta real contra la declarada. */
    private record ResponseCheck(ApiResponse declared, HttpResponse<String> response) {

        void run() {
            var content = declared.getContent().entrySet().iterator().next();
            assertEquals(1, declared.getContent().size());
            assertEquals(Optional.of(content.getKey()), response.headers().firstValue("Content-Type"));
            JsonSchemas.assertValid(
                    "Response " + response.statusCode(),
                    content.getValue().getSchema(),
                    json(response.body()));
            Optional.ofNullable(declared.getHeaders()).orElse(Map.of()).forEach(this::checkHeader);
        }

        private void checkHeader(String name, Header header) {
            Optional<String> value = response.headers().firstValue(name);
            boolean optional = Boolean.FALSE.equals(header.getRequired());
            assertTrue(value.isPresent() || optional, "Missing header " + name);
            value.ifPresent(text ->
                    JsonSchemas.assertValid(name, header.getSchema(), valueOf(header.getSchema(), text)));
        }

        private static JsonNode valueOf(Schema<?> schema, String text) {
            boolean integer = "integer".equals(schema.getType())
                    || Optional.ofNullable(schema.getTypes()).filter(types -> types.contains("integer")).isPresent();
            return integer ? IntNode.valueOf(Integer.parseInt(text)) : TextNode.valueOf(text);
        }
    }

    /** Validación estricta de JSON, formatos incluidos, contra los esquemas de un contrato OpenAPI. */
    private interface JsonSchemas {

        SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(
                SpecificationVersion.DRAFT_2020_12,
                builder -> builder.schemaRegistryConfig(
                        SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));

        static void assertValid(String name, Schema<?> schema, JsonNode value) {
            List<com.networknt.schema.Error> errors =
                    REGISTRY.getSchema(Json31.mapper().<JsonNode>valueToTree(schema)).validate(value);
            if (!errors.isEmpty()) {
                throw new AssertionError(name + " breaks the contract: " + errors + "\n" + value);
            }
        }
    }
}
