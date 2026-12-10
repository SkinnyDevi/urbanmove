package com.urbanmove.analytics.infrastructure.health;

/** Resultado sellado de una comprobación de salud de dependencia. */
public sealed interface ProbeResult permits ProbeResult.Up, ProbeResult.Down {

    /** La dependencia respondió correctamente dentro del timeout. */
    record Up() implements ProbeResult {
    }

    /** La dependencia falló o superó el timeout; el motivo se registra en el log WARN. */
    record Down(String reason) implements ProbeResult {
    }
}
