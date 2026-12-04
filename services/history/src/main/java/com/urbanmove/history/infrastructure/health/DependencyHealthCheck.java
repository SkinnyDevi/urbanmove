package com.urbanmove.history.infrastructure.health;

/** Comprobación de salud de una dependencia externa. */
public interface DependencyHealthCheck {
    String name();

    boolean isUp();

    default boolean critical() {
        return true;
    }
}
