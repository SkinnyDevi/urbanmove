package com.urbanmove.reservations.architecture.usecases.events.started.rule;

import com.urbanmove.reservations.architecture.usecases.events.started.RideStartedContext;
import com.urbanmove.reservations.architecture.usecases.events.started.RideStartedPlanAccumulator;

/** Estrategia componible (OCP) evaluada al consumir `RideStarted` para construir el plan transaccional. */
public interface RideStartedRule {

    String STALE_FOR_RESERVATION = "Stale RideStarted ignored for reservation created after ride finished";

    void evaluate(RideStartedContext context, RideStartedPlanAccumulator plan);
}
