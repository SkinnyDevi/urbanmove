package com.urbanmove.reservations.architecture.ports.out.persistence.ride;

import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ConvertedReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;

/** Efecto tipado sobre una reserva producido por las reglas componibles de `RideStarted`. */
public sealed interface RideStartedEffect {

    record ConvertReservation(ConvertedReservation converted, long expectedVersion) implements RideStartedEffect {}

    record CompensateReservation(
            CancelledReservation cancelled, long expectedVersion, EventDispatcher.OutgoingEvent event)
            implements RideStartedEffect {}

    record ExpireReservation(ExpiredReservation expired, long expectedVersion, EventDispatcher.OutgoingEvent event)
            implements RideStartedEffect {}
}
