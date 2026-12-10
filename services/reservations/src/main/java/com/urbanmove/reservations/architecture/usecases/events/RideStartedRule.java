package com.urbanmove.reservations.architecture.usecases.events;

/** Estrategia componible (OCP) evaluada al consumir `RideStarted` para construir el plan transaccional. */
public interface RideStartedRule {

    void evaluate(RideStartedContext context, RideStartedPlanAccumulator accumulator);
}
