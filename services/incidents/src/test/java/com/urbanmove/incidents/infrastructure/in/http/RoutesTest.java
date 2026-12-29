package com.urbanmove.incidents.infrastructure.in.http;

import static com.urbanmove.incidents.contract.ServiceContract.INCIDENTS;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.incidents.api.ScriptedUseCases;
import com.urbanmove.incidents.api.Tokens;
import com.urbanmove.incidents.infrastructure.http.CurrentRequest;
import com.urbanmove.incidents.infrastructure.security.TokenVerifier;
import io.javalin.Javalin;
import java.time.Clock;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Las rutas registradas son exactamente las operaciones del contrato. */
class RoutesTest {

    @Test
    void everyRouteIsInTheContractAndEveryOperationHasARoute() {
        IncidentsApi api = new IncidentsApi(
                new ScriptedUseCases().asUseCases(),
                new TokenVerifier(Tokens.SECRET, Clock.systemUTC()),
                new CurrentRequest(),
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
