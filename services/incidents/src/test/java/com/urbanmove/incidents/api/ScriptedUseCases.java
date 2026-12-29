package com.urbanmove.incidents.api;

import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.in.incident.GetIncident;
import com.urbanmove.incidents.architecture.ports.in.incident.ListIncidents;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import com.urbanmove.incidents.infrastructure.in.http.UseCases;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;

/** Casos de uso que apuntan lo que reciben y devuelven lo que prepara cada test. */
public final class ScriptedUseCases {

    private final List<Object> received = new CopyOnWriteArrayList<>();
    private volatile UnaryOperator<Object> outcome = input -> {
        throw new AssertionError("No use case should run");
    };

    public void answerWith(Object newOutcome) {
        run(input -> newOutcome);
    }

    /** Convierte cada comando o consulta en su resultado, en el hilo de la petición. */
    public void run(UnaryOperator<Object> work) {
        outcome = work;
    }

    /** Comandos y consultas recibidos, en orden. */
    public List<Object> received() {
        return received;
    }

    public UseCases asUseCases() {
        return new UseCases(
                command -> (ReportIncident.Outcome) outcomeOf(command),
                query -> (GetIncident.Outcome) outcomeOf(query),
                query -> (ListIncidents.Outcome) outcomeOf(query),
                command -> (PerformIncidentAction.Outcome) outcomeOf(command));
    }

    private Object outcomeOf(Object input) {
        received.add(input);
        return outcome.apply(input);
    }
}
