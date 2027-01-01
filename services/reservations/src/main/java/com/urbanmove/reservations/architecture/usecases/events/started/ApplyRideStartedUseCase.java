package com.urbanmove.reservations.architecture.usecases.events.started;

import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.ProcessedEvents;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideEventWriter;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.RideStartedRule;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** Caso de uso: consumir `RideStarted` componiendo las reglas R1–R5 y guarda A1 en una única transacción. */
public final class ApplyRideStartedUseCase implements ApplyRideStarted {

    public static final Duration STALE_HORIZON = Duration.ofDays(7);
    public static final int MAX_ATTEMPTS = 6;

    private static final String EVENT_TYPE = "RideStarted";

    private final RideStartedContextLoader contexts;
    private final RideEventWriter writer;
    private final ProcessedEvents processedEvents;
    private final EventDispatcher events;
    private final List<RideStartedRule> rules;
    private final Clock clock;

    public ApplyRideStartedUseCase(
            ReservationReader reader,
            RideEventWriter writer,
            ProcessedEvents processedEvents,
            EventDispatcher events,
            List<RideStartedRule> rules,
            Clock clock) {
        this.contexts = new RideStartedContextLoader(Objects.requireNonNull(reader, "reader"));
        this.writer = Objects.requireNonNull(writer, "writer");
        this.processedEvents = Objects.requireNonNull(processedEvents, "processedEvents");
        this.events = Objects.requireNonNull(events, "events");
        this.rules = List.copyOf(Objects.requireNonNull(rules, "rules"));
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        if (processedEvents.exists(command.eventId())) {
            return new Result.Duplicate();
        }
        Instant now = clock.instant();
        return now.minus(STALE_HORIZON).isAfter(command.startedAt()) ? ignoreStale(command, now) : apply(command);
    }

    private Result ignoreStale(Command command, Instant now) {
        return switch (processedEvents.markProcessed(command.eventId(), EVENT_TYPE, now)) {
            case MARKED -> new Result.StaleIgnored("Stale RideStarted older than 7d horizon ignored");
            case DUPLICATE -> new Result.Duplicate();
        };
    }

    /** La transacción es todo o nada: cada conflicto obliga a releer y a reevaluar todas las reglas. */
    private Result apply(Command command) {
        boolean markerWritable = true;
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            RideStartedContext context = contexts.load(command, clock.instant(), markerWritable);
            RideStartedPlanAccumulator plan = evaluateRules(context);
            switch (writer.applyRideStarted(plan.planFor(context))) {
                case RideEventWriter.RideStartedOutcome.Applied _ -> {
                    return applied(plan);
                }
                case RideEventWriter.RideStartedOutcome.Duplicate _ -> {
                    return new Result.Duplicate();
                }
                case RideEventWriter.RideStartedOutcome.ActiveRideMarkerConflict _ -> markerWritable = false;
                case RideEventWriter.RideStartedOutcome.HoldStateConflict _ -> { }
            }
        }
        throw new IllegalStateException("Exceeded maximum retries applying RideStarted event " + command.eventId());
    }

    private RideStartedPlanAccumulator evaluateRules(RideStartedContext context) {
        RideStartedPlanAccumulator plan = new RideStartedPlanAccumulator();
        rules.forEach(rule -> rule.evaluate(context, plan));
        return plan;
    }

    private Result applied(RideStartedPlanAccumulator plan) {
        List<EventDispatcher.OutgoingEvent> outgoing = plan.outgoingEvents();
        if (!outgoing.isEmpty()) {
            events.dispatch(outgoing);
        }
        return new Result.Applied(plan.summary());
    }
}
