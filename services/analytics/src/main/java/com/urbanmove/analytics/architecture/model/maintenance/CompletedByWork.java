package com.urbanmove.analytics.architecture.model.maintenance;

/** Conteo de trabajos realizados en órdenes de mantenimiento completadas. */
public record CompletedByWork(
        int recharge,
        int repair,
        int inspection) {
}
