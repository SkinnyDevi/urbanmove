/** Lo que envían de verdad los adaptadores del trayecto cumple los contratos de zones, availability, reservations y rides. */
import { describe, expect, it } from 'vitest';
import { HttpAvailableVehicles, HttpReservations, HttpRides, HttpZoneCatalog } from '../../src/infrastructure/tripApis';
import { httpClient, json } from '../doubles';
import {
  activeReservation,
  activeRide,
  cancelledReservation,
  finishedRide,
  page,
  USER_ID,
  vehicle,
  zone,
} from '../fixtures';
import { expectRequest, expectResponse } from './openapi';

const KEY = '3b241101-e2bb-4255-8caf-4136c566a962';

/** Ejecuta el adaptador contra una respuesta válida y comprueba la petición; devuelve lo que entiende el adaptador. */
async function exchange<Api, T>(
  Adapter: new (http: ReturnType<typeof httpClient>['http']) => Api,
  use: (api: Api) => Promise<T>,
  [service, operationId, status]: [string, string, number],
  body: unknown,
): Promise<{ result: T; url: string }> {
  expectResponse(service, operationId, status, body);
  const { http, calls } = httpClient([json(status, body)]);
  const result = await use(new Adapter(http));
  expect(calls).toHaveLength(1);
  expectRequest(calls[0], operationId);
  return { result, url: calls[0].url };
}

describe('zones and vehicles', () => {
  it('lists the zones', async () => {
    const { result } = await exchange(HttpZoneCatalog, (api) => api.all(), ['zones', 'listZones', 200], { items: [zone()] });

    expect(result).toEqual([zone()]);
  });

  it('searches the available vehicles of a zone and type, page by page', async () => {
    const body = page([vehicle()], 'next');
    const { result, url } = await exchange(
      HttpAvailableVehicles,
      (api) => api.search({ zoneId: 'tafira', vehicleType: 'SCOOTER', cursor: 'abc' }),
      ['availability', 'listVehicleAvailability', 200],
      body,
    );

    expect(result).toEqual(body);
    expect(url).toBe('/api/availability/availability/vehicles?zoneId=tafira&vehicleType=SCOOTER&status=AVAILABLE&limit=20&cursor=abc');
  });
});

describe('reservations', () => {
  it('reads one', async () => {
    const { result } = await exchange(
      HttpReservations,
      (api) => api.byId('res-0123'),
      ['reservations', 'getReservation', 200],
      activeReservation(),
    );

    expect(result).toEqual(activeReservation());
  });

  it('lists those of the user by status', async () => {
    const { url } = await exchange(
      HttpReservations,
      (api) => api.list({ userId: USER_ID, statuses: ['ACTIVE', 'EXPIRED'], cursor: 'abc' }),
      ['reservations', 'listReservations', 200],
      page([activeReservation()]),
    );

    expect(url).toBe('/api/reservations/reservations?userId=usr-0007&status=ACTIVE%2CEXPIRED&limit=20&cursor=abc');
  });

  it('creates one', async () => {
    const { result } = await exchange(
      HttpReservations,
      (api) => api.create('veh-0042', KEY),
      ['reservations', 'createReservation', 201],
      activeReservation(),
    );

    expect(result).toEqual(activeReservation());
  });

  it.each([['He cambiado de planes'], [undefined]])('cancels one with the reason %s', async (reason) => {
    const { result } = await exchange(
      HttpReservations,
      (api) => api.cancel({ reservationId: 'res-0123', reason }, KEY),
      ['reservations', 'cancelReservation', 200],
      cancelledReservation(),
    );

    expect(result).toEqual(cancelledReservation());
  });
});

describe('rides', () => {
  it('reads one', async () => {
    const { result } = await exchange(HttpRides, (api) => api.byId('ride-0456'), ['rides', 'getRide', 200], finishedRide());

    expect(result).toEqual(finishedRide());
  });

  it('lists those of the user, with or without a status', async () => {
    const operation: [string, string, number] = ['rides', 'listRides', 200];
    const body = page([activeRide(), finishedRide()]);

    const active = await exchange(HttpRides, (api) => api.list({ userId: USER_ID, statuses: ['ACTIVE'] }), operation, body);
    const all = await exchange(HttpRides, (api) => api.list({ userId: USER_ID }), operation, body);

    expect(active.url).toBe('/api/rides/rides?userId=usr-0007&status=ACTIVE&limit=20');
    expect(all.url).toBe('/api/rides/rides?userId=usr-0007&limit=20');
  });

  it.each([[{ vehicleId: 'veh-0042', reservationId: 'res-0123' }], [{ vehicleId: 'veh-0042' }]])('starts %j', async (ride) => {
    const { result } = await exchange(HttpRides, (api) => api.start(ride, KEY), ['rides', 'startRide', 201], activeRide());

    expect(result).toEqual(activeRide());
  });

  it.each([[{ destinationZoneId: 'mesa-y-lopez', distanceKm: 6.4 }], [{ destinationZoneId: 'mesa-y-lopez' }]])(
    'finishes with %j',
    async (end) => {
      const { result } = await exchange(
        HttpRides,
        (api) => api.finish({ rideId: 'ride-0456', ...end }, KEY),
        ['rides', 'finishRide', 200],
        finishedRide(),
      );

      expect(result).toEqual(finishedRide());
    },
  );
});
