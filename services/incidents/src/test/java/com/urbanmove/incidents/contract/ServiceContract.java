package com.urbanmove.incidents.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.incidents.http.ReceivedRequest;
import com.urbanmove.incidents.http.StubReply;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Contrato OpenAPI de otro servicio: valida lo que se le envía y lo que un servidor de prueba contesta por él. */
public record ServiceContract(OpenAPI api) {

    public static final ServiceContract MAINTENANCE = read("maintenance");
    public static final ServiceContract AVAILABILITY = read("availability");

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
