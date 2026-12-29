package com.urbanmove.incidents.infrastructure.health;

/** Dependencia ya comprobada. */
record CheckedDependency(DependencyCheck check, ProbeResult result) {

    boolean isUp() {
        return result instanceof ProbeResult.Up;
    }

    /** Si impide trabajar al servicio. */
    boolean isBlocking() {
        return check.critical() && !isUp();
    }
}
