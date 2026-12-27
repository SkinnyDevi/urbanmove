package com.urbanmove.reservations.infrastructure.health;

/** Resultado sellado de una comprobación de salud sobre una dependencia operativa. */
public sealed interface ProbeResult permits ProbeResult.Up, ProbeResult.Down {

    /** La dependencia respondió correctamente dentro del timeout configurado. */
    record Up() implements ProbeResult {
    }

    /** La dependencia falló o no respondió, con el motivo para el registro interno. */
    record Down(String reason) implements ProbeResult {
    }
}
