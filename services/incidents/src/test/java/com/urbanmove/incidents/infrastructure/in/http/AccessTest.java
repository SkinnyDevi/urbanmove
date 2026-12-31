package com.urbanmove.incidents.infrastructure.in.http;

import static com.urbanmove.incidents.contract.ServiceContract.INCIDENTS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.nimbusds.jose.JWSAlgorithm;
import com.urbanmove.incidents.infrastructure.in.http.Call.Operations;
import io.javalin.Javalin;
import java.time.Clock;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.MethodSource;

/** Quién puede llamar a cada operación y en qué orden se comprueba. */
class AccessTest extends ApiScenario {

    static final List<Call> VALID = Operations.ALL;
    static final List<Call> INVALID = Operations.INVALID;

    /** Con un permiso de más o de menos en cualquier ruta, una fila deja de coincidir. */
    private static Stream<Arguments> matrix() {
        return Stream.of(
                arguments(Operations.REPORT, List.of("user")),
                arguments(Operations.LIST, List.of("user", "maintenance", "admin")),
                arguments(Operations.GET, List.of("user", "maintenance", "admin")),
                arguments(Operations.START, List.of("maintenance", "admin")),
                arguments(Operations.RESOLVE, List.of("maintenance", "admin")),
                arguments(Operations.REJECT, List.of("maintenance", "admin")),
                arguments(Operations.RETRY_RELAY, List.of("admin")));
    }

    @ParameterizedTest
    @MethodSource("matrix")
    void eachOperationAdmitsExactlyItsRoles(Call operation, List<String> allowed) {
        for (String role : List.of("user", "maintenance", "admin")) {
            useCases.received().clear();
            int status = send(operation.as(Tokens.of("usr-0007", role))).statusCode();
            assertEquals(allowed.contains(role), useCases.received().size() == 1, role);
            assertEquals(allowed.contains(role), status != 403, role);
        }
    }

    @ParameterizedTest
    @FieldSource("INVALID")
    void aMissingTokenIsReportedBeforeAnythingElse(Call operation) {
        assertProblem(401, "/problems/unauthorized", send(operation));
    }

    @ParameterizedTest
    @FieldSource("INVALID")
    void aForbiddenCallerIsReportedBeforeTheFormat(Call operation) {
        assertProblem(403, "/problems/forbidden", send(operation.as(Tokens.of("usr-0007", "unknown"))));
    }

    @ParameterizedTest
    @FieldSource("INVALID")
    void theFormatIsCheckedBeforeTheUseCase(Call operation) {
        String anyone = Tokens.of("usr-0007", "user", "maintenance", "admin");
        assertProblem(400, "/problems/validation", send(operation.as(anyone)));
        assertEquals(List.of(), useCases.received());
    }

    @ParameterizedTest
    @FieldSource({"VALID", "INVALID"})
    void aServiceIsForbiddenEverywhereEvenWithEveryRole(Call operation) {
        String service = Tokens.of("svc-relocation", "user", "maintenance", "admin");
        assertProblem(403, "/problems/forbidden", send(operation.as(service)));
        assertEquals(List.of(), useCases.received());
    }

    @ParameterizedTest
    @MethodSource("rejectedCredentials")
    void aTokenThatIdentifiesNobodyIsUnauthorized(String authorization) {
        for (Call operation : Operations.ALL) {
            assertProblem(
                    401, "/problems/unauthorized", send(operation.with("Authorization", authorization)));
        }
        assertEquals(List.of(), useCases.received());
    }

    private static Stream<String> rejectedCredentials() {
        Tokens valid = Tokens.valid("usr-0007", "user", "maintenance", "admin");
        return Stream.of(
                "Bearer",
                "Bearer ",
                "Bearer not-a-token",
                "Basic " + valid.signed(),
                valid.signed(),
                "Bearer " + valid.with("exp", new Date(0)).signed(),
                "Bearer " + valid.signedWith(JWSAlgorithm.HS256, "another-test-only-secret-of-32-chars").signed());
    }

    @Test
    void healthIsPublicAlsoWithABrokenToken() {
        assertEquals(200, send(Call.get("/health")).statusCode());
        assertEquals(200, send(Call.get("/health").as("broken")).statusCode());
    }

    /** Las rutas registradas son exactamente las operaciones del contrato. */
    @Test
    void everyRouteIsInTheContractAndEveryOperationHasARoute() {
        IncidentsHttpApi api = new IncidentsHttpApi(
                useCases.asUseCases(),
                new TokenVerifier(Tokens.SECRET, Clock.systemUTC()),
                currentRequest,
                ctx -> { });
        Set<String> routes = Javalin.create(config -> api.registerIn(config.routes))
                .unsafe
                .internalRouter
                .allHttpHandlers()
                .stream()
                .filter(route -> route.endpoint.method.isHttpMethod())
                .map(route -> route.endpoint.method.name() + " " + route.endpoint.path)
                .collect(Collectors.toCollection(TreeSet::new));
        Set<String> operations = INCIDENTS.responses().stream()
                .map(response -> response.substring(0, response.lastIndexOf(' ')))
                .collect(Collectors.toCollection(TreeSet::new));
        assertEquals(operations, routes);
    }
}
