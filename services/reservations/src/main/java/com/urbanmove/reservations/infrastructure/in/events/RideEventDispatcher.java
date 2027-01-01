package com.urbanmove.reservations.infrastructure.in.events;

import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideFinished;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Entrega cada evento de viaje a su caso de uso y registra el desenlace. */
public final class RideEventDispatcher {

    private static final Logger log = LoggerFactory.getLogger(RideEventDispatcher.class);

    private final ApplyRideStarted applyRideStarted;
    private final ApplyRideFinished applyRideFinished;

    public RideEventDispatcher(ApplyRideStarted applyRideStarted, ApplyRideFinished applyRideFinished) {
        this.applyRideStarted = Objects.requireNonNull(applyRideStarted, "applyRideStarted");
        this.applyRideFinished = Objects.requireNonNull(applyRideFinished, "applyRideFinished");
    }

    void dispatch(EventTranslator.TranslatedEvent event) {
        switch (event) {
            case EventTranslator.TranslatedEvent.RideStarted(var cmd) -> handleRideStarted(cmd);
            case EventTranslator.TranslatedEvent.RideFinished(var cmd) -> handleRideFinished(cmd);
        }
    }

    private void handleRideStarted(ApplyRideStarted.Command cmd) {
        switch (applyRideStarted.execute(cmd)) {
            case ApplyRideStarted.Result.Applied(var summary) -> logApplied(cmd, summary);
            case ApplyRideStarted.Result.Duplicate _ -> log.atInfo()
                    .addKeyValue("eventId", cmd.eventId().toString())
                    .log("Duplicate event ignored");
            case ApplyRideStarted.Result.StaleIgnored(var reason) -> log.atWarn()
                    .addKeyValue("eventId", cmd.eventId().toString())
                    .addKeyValue("rideId", cmd.rideId().value())
                    .log(reason);
        }
    }

    private static void logApplied(ApplyRideStarted.Command cmd, ApplyRideStarted.AppliedSummary summary) {
        for (String warning : summary.auditWarnings()) {
            log.atWarn()
                    .addKeyValue("eventId", cmd.eventId().toString())
                    .addKeyValue("rideId", cmd.rideId().value())
                    .addKeyValue("vehicleId", cmd.vehicleId().value())
                    .log(warning);
        }
        log.atInfo()
                .addKeyValue("eventId", cmd.eventId().toString())
                .addKeyValue("rideId", cmd.rideId().value())
                .addKeyValue("vehicleId", cmd.vehicleId().value())
                .addKeyValue("activeRideMarkerWritten", summary.activeRideMarkerWritten())
                .addKeyValue("compensatedCount", summary.compensatedReservationIds().size())
                .addKeyValue("expiredCount", summary.expiredReservationIds().size())
                .log("RideStarted applied");
    }

    private void handleRideFinished(ApplyRideFinished.Command cmd) {
        switch (applyRideFinished.execute(cmd)) {
            case ApplyRideFinished.Result.MarkerReleasedOrAbsent _ -> logFinished(cmd, "released_or_absent");
            case ApplyRideFinished.Result.MarkerOwnedByOtherRide _ -> logFinished(cmd, "owned_by_other_ride");
            case ApplyRideFinished.Result.Duplicate _ -> log.atInfo()
                    .addKeyValue("eventId", cmd.eventId().toString())
                    .log("Duplicate event ignored");
        }
    }

    private static void logFinished(ApplyRideFinished.Command cmd, String activeRideMarker) {
        log.atInfo()
                .addKeyValue("eventId", cmd.eventId().toString())
                .addKeyValue("rideId", cmd.rideId().value())
                .addKeyValue("vehicleId", cmd.vehicleId().value())
                .addKeyValue("activeRideMarker", activeRideMarker)
                .log("RideFinished applied");
    }
}
