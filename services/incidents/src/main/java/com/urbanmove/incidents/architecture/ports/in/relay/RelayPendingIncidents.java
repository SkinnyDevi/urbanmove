package com.urbanmove.incidents.architecture.ports.in.relay;

import java.util.function.Consumer;

/** Puerto de entrada para enviar a `maintenance` los relés vencidos. */
public interface RelayPendingIncidents {

    /**
     * Procesa hasta `limit` relés y entrega cada resultado antes de empezar el siguiente, por si este falla.
     *
     * @throws UnexpectedRelayException si falla algo inesperado al procesar uno de ellos; los siguientes no se procesan
     */
    void execute(int limit, Consumer<RelayOutcome> onOutcome);
}
