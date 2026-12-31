/** Feature de vehículos, reserva, viaje y ruta de llegada: aquí se conectan sus flujos y pantallas. */
import { ExpectedTrip } from '../application/expectedTrip';
import { FleetWorkflow } from '../application/fleetWorkflow';
import { ReservationWorkflow } from '../application/reservationWorkflow';
import { RideWorkflow } from '../application/rideWorkflow';
import { VehicleClaims } from '../application/vehicleClaims';
import { HttpAvailableVehicles, HttpReservations, HttpRides } from '../infrastructure/tripApis';
import { links, PATHS } from '../interfaces/ui/routes';
import { arrivalScreen } from '../interfaces/ui/trip/arrivalView';
import { reservationScreen } from '../interfaces/ui/trip/reservationView';
import { rideScreen } from '../interfaces/ui/trip/rideView';
import '../interfaces/ui/trip/trip.css';
import type { TripScreens } from '../interfaces/ui/trip/tripPieces';
import { vehiclesScreen } from '../interfaces/ui/trip/vehiclesView';
import type { AppCore, FeatureFactory } from './core';

/** No dependen del trayecto, así que se pueden usar mientras se averigua. El perfil no está: desde él se da de baja la cuenta. */
const USABLE_MEANWHILE: readonly string[] = [
  PATHS.history,
  PATHS.rideDetail,
  PATHS.incidents,
  PATHS.newIncident,
  PATHS.incidentDetail,
];

export const tripFeature: FeatureFactory = (core) => {
  const screens = tripScreens(core);
  return {
    routes: [
      { path: PATHS.home, title: 'Tu trayecto', access: 'signed-in', render: (context) => arrivalScreen(screens, context) },
      { path: PATHS.vehicles, title: 'Vehículos', access: 'signed-in', render: (context) => vehiclesScreen(screens, context) },
      { path: PATHS.reservation, title: 'Mi reserva', access: 'signed-in', render: (context) => reservationScreen(screens, context) },
      { path: PATHS.ride, title: 'Mi viaje', access: 'signed-in', render: (context) => rideScreen(screens, context) },
    ],
    // Quien sale a mitad de reservar o de empezar un viaje pasa por la pantalla de inicio, que averigua si llegó a crearse.
    guard: ({ userId }, requested) =>
      screens.expected.isExpectedBy(userId) && !USABLE_MEANWHILE.includes(requested) ? links.home() : null,
  };
};

function tripScreens({ http, clock, scheduler, actions, activeTrip: trips, pendingTrip: pending, zones, notifier }: AppCore): TripScreens {
  const fleet = new FleetWorkflow({ vehicles: new HttpAvailableVehicles(http), trips, clock });
  const expected = new ExpectedTrip({ trips, pending, clock, scheduler });
  const claims = new VehicleClaims({ trips, expected, fleet });
  return {
    fleet,
    expected,
    reservations: new ReservationWorkflow({ reservations: new HttpReservations(http), claims, trips, actions, clock, scheduler }),
    rides: new RideWorkflow({ rides: new HttpRides(http), claims, trips, actions, scheduler }),
    trips,
    zones,
    notifier,
    clock,
    scheduler,
  };
}
