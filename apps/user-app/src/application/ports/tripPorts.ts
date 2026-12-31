/** Puertos del trayecto: lo que la app necesita de zones, availability, reservations y rides. */
import type { Page, VehicleAvailability, VehicleType, Zone } from '../../domain/fleet';
import type { Reservation, ReservationStatus } from '../../domain/reservation';
import type { FinishedRide, Ride, RideStatus } from '../../domain/ride';
import type { RequestOptions } from './devicePorts';

export interface ZoneCatalog {
  all(options?: RequestOptions): Promise<Zone[]>;
}

export interface VehicleQuery {
  zoneId?: string;
  vehicleType?: VehicleType;
  cursor?: string;
}

export interface AvailableVehicles {
  search(query: VehicleQuery, options?: RequestOptions): Promise<Page<VehicleAvailability>>;
}

/** `userId` es obligatorio: sin él, un token que además tenga rol admin recibiría lo de todo el mundo. */
export interface TripQuery<Status> {
  userId: string;
  statuses?: readonly Status[];
  cursor?: string;
}

export interface ReservationReader {
  /** Lectura consistente. */
  byId(reservationId: string, options?: RequestOptions): Promise<Reservation>;
  /** Eventualmente consistente; con filtro puede devolver una página vacía que sí tiene nextCursor. */
  list(query: TripQuery<ReservationStatus>, options?: RequestOptions): Promise<Page<Reservation>>;
}

export interface Cancellation {
  reservationId: string;
  reason?: string;
}

export interface ReservationWriter {
  /**
   * Repetir la clave devuelve la reserva original, que puede haber dejado de estar ACTIVE: se llama desde
   * IdempotentActions.run con isActiveReservation como tercer argumento.
   */
  create(vehicleId: string, idempotencyKey: string, options?: RequestOptions): Promise<Reservation>;
  cancel(cancellation: Cancellation, idempotencyKey: string, options?: RequestOptions): Promise<Reservation>;
}

export interface RideReader {
  /** Lectura consistente. */
  byId(rideId: string, options?: RequestOptions): Promise<Ride>;
  /** Eventualmente consistente: puede faltar un viaje recién empezado o seguir ACTIVE uno recién terminado. */
  list(query: TripQuery<RideStatus>, options?: RequestOptions): Promise<Page<Ride>>;
}

export interface NewRide {
  vehicleId: string;
  reservationId?: string;
}

export interface RideEnd {
  rideId: string;
  destinationZoneId: string;
  distanceKm?: number;
}

export interface RideWriter {
  /** Repetir la clave devuelve el viaje original, que puede estar ya FINISHED: se llama igual, con isActiveRide. */
  start(ride: NewRide, idempotencyKey: string, options?: RequestOptions): Promise<Ride>;
  finish(end: RideEnd, idempotencyKey: string, options?: RequestOptions): Promise<FinishedRide>;
}
