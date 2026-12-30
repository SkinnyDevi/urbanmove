/** Adaptadores HTTP del trayecto: zones, availability, reservations y rides detrás del proxy /api/<servicio>. */
import type { RequestOptions } from '../application/ports/devicePorts';
import type {
  AvailableVehicles,
  NewRide,
  ReservationReader,
  ReservationWriter,
  RideEnd,
  RideReader,
  RideWriter,
  TripQuery,
  VehicleQuery,
  ZoneCatalog,
} from '../application/ports/tripPorts';
import type { Page, VehicleAvailability, Zone } from '../domain/fleet';
import type { Reservation, ReservationStatus } from '../domain/reservation';
import type { FinishedRide, Ride, RideStatus } from '../domain/ride';
import type { HttpClient } from './httpClient';

const PAGE_SIZE = 20;
const RESERVATIONS = '/api/reservations/reservations';
const RIDES = '/api/rides/rides';

export class HttpZoneCatalog implements ZoneCatalog {
  constructor(private readonly http: HttpClient) {}

  async all({ signal }: RequestOptions = {}): Promise<Zone[]> {
    return (await this.http.send<{ items: Zone[] }>({ method: 'GET', path: '/api/zones/zones', signal })).items;
  }
}

export class HttpAvailableVehicles implements AvailableVehicles {
  constructor(private readonly http: HttpClient) {}

  search(query: VehicleQuery, { signal }: RequestOptions = {}): Promise<Page<VehicleAvailability>> {
    return this.http.send({
      method: 'GET',
      path: '/api/availability/availability/vehicles',
      query: { zoneId: query.zoneId, vehicleType: query.vehicleType, status: 'AVAILABLE', limit: PAGE_SIZE, cursor: query.cursor },
      signal,
    });
  }
}

export class HttpReservations implements ReservationReader, ReservationWriter {
  constructor(private readonly http: HttpClient) {}

  byId(reservationId: string, { signal }: RequestOptions = {}): Promise<Reservation> {
    return this.http.send({ method: 'GET', path: `${RESERVATIONS}/${encodeURIComponent(reservationId)}`, signal });
  }

  list(query: TripQuery<ReservationStatus>, { signal }: RequestOptions = {}): Promise<Page<Reservation>> {
    return this.http.send({ method: 'GET', path: RESERVATIONS, query: listQuery(query), signal });
  }

  create(vehicleId: string, idempotencyKey: string, { signal }: RequestOptions = {}): Promise<Reservation> {
    return this.http.send({ method: 'POST', path: RESERVATIONS, body: { vehicleId }, idempotencyKey, signal });
  }

  cancel(
    reservationId: string,
    reason: string | undefined,
    idempotencyKey: string,
    { signal }: RequestOptions = {},
  ): Promise<Reservation> {
    return this.http.send({
      method: 'POST',
      path: `${RESERVATIONS}/${encodeURIComponent(reservationId)}/cancel`,
      body: reason === undefined ? undefined : { reason },
      idempotencyKey,
      signal,
    });
  }
}

export class HttpRides implements RideReader, RideWriter {
  constructor(private readonly http: HttpClient) {}

  byId(rideId: string, { signal }: RequestOptions = {}): Promise<Ride> {
    return this.http.send({ method: 'GET', path: `${RIDES}/${encodeURIComponent(rideId)}`, signal });
  }

  list(query: TripQuery<RideStatus>, { signal }: RequestOptions = {}): Promise<Page<Ride>> {
    return this.http.send({ method: 'GET', path: RIDES, query: listQuery(query), signal });
  }

  start(ride: NewRide, idempotencyKey: string, { signal }: RequestOptions = {}): Promise<Ride> {
    return this.http.send({ method: 'POST', path: RIDES, body: ride, idempotencyKey, signal });
  }

  finish(rideId: string, end: RideEnd, idempotencyKey: string, { signal }: RequestOptions = {}): Promise<FinishedRide> {
    return this.http.send({
      method: 'POST',
      path: `${RIDES}/${encodeURIComponent(rideId)}/finish`,
      body: end,
      idempotencyKey,
      signal,
    });
  }
}

function listQuery(query: TripQuery<string>) {
  return { userId: query.userId, status: query.statuses, limit: PAGE_SIZE, cursor: query.cursor };
}
