/** Adaptadores del trayecto: salir de la pantalla cancela cualquiera de sus peticiones. */
import { describe, expect, it } from 'vitest';
import { CancelledError } from '../../src/application/apiError';
import type { RequestOptions } from '../../src/application/ports/devicePorts';
import type { HttpClient } from '../../src/infrastructure/httpClient';
import { HttpAvailableVehicles, HttpReservations, HttpRides, HttpZoneCatalog } from '../../src/infrastructure/tripApis';
import { hangingReply, httpClient } from '../doubles';
import { USER_ID } from '../fixtures';

type Use = (http: HttpClient, options: RequestOptions) => Promise<unknown>;

describe('trip adapters', () => {
  it.each<[string, Use]>([
    ['zones', (http, options) => new HttpZoneCatalog(http).all(options)],
    ['vehicles', (http, options) => new HttpAvailableVehicles(http).search({}, options)],
    ['a reservation', (http, options) => new HttpReservations(http).byId('res-1', options)],
    ['reservations', (http, options) => new HttpReservations(http).list({ userId: USER_ID }, options)],
    ['create reservation', (http, options) => new HttpReservations(http).create('veh-1', 'key', options)],
    ['cancel reservation', (http, options) => new HttpReservations(http).cancel({ reservationId: 'res-1' }, 'key', options)],
    ['a ride', (http, options) => new HttpRides(http).byId('ride-1', options)],
    ['rides', (http, options) => new HttpRides(http).list({ userId: USER_ID }, options)],
    ['start ride', (http, options) => new HttpRides(http).start({ vehicleId: 'veh-1' }, 'key', options)],
    ['finish ride', (http, options) => new HttpRides(http).finish({ rideId: 'ride-1', destinationZoneId: 'tafira' }, 'key', options)],
  ])('%s: the request is cancelled when the user leaves the screen', async (_name, use) => {
    const { http, calls } = httpClient([hangingReply]);
    const leaving = new AbortController();
    const result = use(http, { signal: leaving.signal });

    leaving.abort();

    await expect(result).rejects.toThrow(CancelledError);
    expect(calls[0].init.signal?.aborted).toBe(true);
  });
});
