package com.urbanmove.incidents.infrastructure.health;

import java.util.UUID;

/** Dependencia del servicio que se comprueba en `/health`. */
public interface DependencyCheck {

    String name();

    /** Si es crítica, el servicio no puede trabajar sin ella. */
    boolean critical();

    /** Una excepción equivale a que la dependencia no funciona. */
    ProbeResult probe(UUID correlationId);
}
