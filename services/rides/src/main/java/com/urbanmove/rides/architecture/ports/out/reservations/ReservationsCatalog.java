package com.urbanmove.rides.architecture.ports.out.reservations;

import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;

/** Puerto de salida para validar reservas y apartados en el servicio `reservations`. */
public interface ReservationsCatalog {

    ReservationLookupResult getReservation(ReservationId reservationId);

    VehicleHoldLookupResult getVehicleHold(VehicleId vehicleId);

    sealed interface ReservationLookupResult
            permits ReservationLookupResult.Found,
                    ReservationLookupResult.NotFound,
                    ReservationLookupResult.Forbidden,
                    ReservationLookupResult.Unavailable {

        record Found(ReservationId reservationId, UserId userId, VehicleId vehicleId, String status)
                implements ReservationLookupResult {
        }

        record NotFound() implements ReservationLookupResult {
        }

        record Forbidden() implements ReservationLookupResult {
        }

        record Unavailable() implements ReservationLookupResult {
        }
    }

    sealed interface VehicleHoldLookupResult
            permits VehicleHoldLookupResult.Free,
                    VehicleHoldLookupResult.HeldByRequester,
                    VehicleHoldLookupResult.HeldByAnother,
                    VehicleHoldLookupResult.Unavailable {

        record Free() implements VehicleHoldLookupResult {
        }

        record HeldByRequester(ReservationId reservationId) implements VehicleHoldLookupResult {
        }

        record HeldByAnother() implements VehicleHoldLookupResult {
        }

        record Unavailable() implements VehicleHoldLookupResult {
        }
    }
}
