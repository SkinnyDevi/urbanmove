/** Viaje en curso o terminado: solo el terminado tiene destino, duración y coste preliminar. */
import type { VehicleType } from './fleet';

export interface Money {
  amount: number;
  currency: 'EUR';
}

interface RideDetails {
  rideId: string;
  vehicleId: string;
  vehicleType: VehicleType;
  userId: string;
  reservationId: string | null;
  originZoneId: string;
  startedAt: string;
}

export interface ActiveRide extends RideDetails {
  status: 'ACTIVE';
  destinationZoneId: null;
  finishedAt: null;
  durationSeconds: null;
  distanceKm: null;
}

export interface FinishedRide extends RideDetails {
  status: 'FINISHED';
  destinationZoneId: string;
  finishedAt: string;
  durationSeconds: number;
  distanceKm: number | null;
  preliminaryCost: Money;
}

export type Ride = ActiveRide | FinishedRide;
export type RideStatus = Ride['status'];

export function isActiveRide(ride: Ride): ride is ActiveRide {
  return ride.status === 'ACTIVE';
}

/** Segundos enteros desde que empezó el viaje; nunca negativos aunque el reloj vaya algo atrasado. */
export function elapsed(startedAt: string, now: Date): number {
  return Math.max(0, Math.floor((now.getTime() - new Date(startedAt).getTime()) / 1000));
}

export function distanceProblem(distanceKm: number): string | null {
  return Number.isFinite(distanceKm) && distanceKm >= 0 ? null : 'La distancia debe ser un número de kilómetros mayor o igual que 0';
}
