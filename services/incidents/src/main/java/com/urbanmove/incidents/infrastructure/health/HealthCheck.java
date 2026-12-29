package com.urbanmove.incidents.infrastructure.health;

import java.util.UUID;

/** Dependencia del servicio que se comprueba en `/health`. */
public interface HealthCheck {

    String name();

    /** Si es crítica, el servicio no puede trabajar sin ella. */
    boolean critical();

    /** Una excepción equivale a que la dependencia no funciona. */
    ProbeResult probe(UUID correlationId);

    /** Resultado de comprobar una dependencia. */
    sealed interface ProbeResult {

        /** Responde y se puede usar. */
        record Up() implements ProbeResult {
        }

        /** No se puede usar; el motivo es solo para los logs. */
        record Down(String reason) implements ProbeResult {
        }
    }
}
