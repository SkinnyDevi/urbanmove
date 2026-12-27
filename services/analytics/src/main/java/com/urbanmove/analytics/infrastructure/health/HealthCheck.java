package com.urbanmove.analytics.infrastructure.health;

/** Contrato de comprobación operativa de salud para una dependencia externa. */
public interface HealthCheck {

    String name();

    boolean critical();

    ProbeResult check();
}
