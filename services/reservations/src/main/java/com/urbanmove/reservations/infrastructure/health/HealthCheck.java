package com.urbanmove.reservations.infrastructure.health;

/** Contrato operativo de una comprobación de salud sobre una dependencia externa (ADR-008 D8). */
public interface HealthCheck {

    String name();

    boolean critical();

    ProbeResult check();
}
