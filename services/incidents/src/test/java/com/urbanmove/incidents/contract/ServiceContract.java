package com.urbanmove.incidents.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.incidents.infrastructure.http.StubServer.ReceivedRequest;
import com.urbanmove.incidents.infrastructure.http.StubServer.StubReply;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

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

    static JsonNode json(String text) {
        try {
            return Json31.mapper().readTree(text);
        } catch (JsonProcessingException malformed) {
            throw new AssertionError("Not a JSON document: " + text, malformed);
        }
    }
}
