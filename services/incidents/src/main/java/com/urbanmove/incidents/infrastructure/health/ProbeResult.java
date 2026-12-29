package com.urbanmove.incidents.infrastructure.health;

/** Resultado de comprobar una dependencia. */
public sealed interface ProbeResult {

    /** Responde y se puede usar. */
    record Up() implements ProbeResult {
    }

    /** No se puede usar; el motivo es solo para los logs. */
    record Down(String reason) implements ProbeResult {
    }
}
