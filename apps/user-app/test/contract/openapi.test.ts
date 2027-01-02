/** El propio arnés: cada tipo de incumplimiento hace fallar el test con un mensaje que dice qué está mal. */
import { describe, expect, it } from 'vitest';
import type { HttpRequest } from '../../src/infrastructure/httpClient';
import { httpClient, noContent, type Call } from '../doubles';
import { activeRide, page, problemBody, vehicle, zone } from '../fixtures';
import { ContractFiles } from './contractFiles';
import { expectRequest, expectResponse } from './openapi';

const KEY = '3b241101-e2bb-4255-8caf-4136c566a962';
const START: HttpRequest = { method: 'POST', path: '/api/rides/rides', body: { vehicleId: 'veh-1' }, idempotencyKey: KEY };
const LIST: HttpRequest = { method: 'GET', path: '/api/rides/rides', query: { status: ['ACTIVE'], limit: 20 } };
const LOGIN: HttpRequest = {
  method: 'POST',
  path: '/api/identity/auth/login',
  body: { email: 'laura@example.com', password: 'secret' },
  anonymous: true,
};

/** Comprueba lo que envía el cliente HTTP de verdad para esa petición. */
async function check(request: HttpRequest, operationId: string): Promise<void> {
  const { http, calls } = httpClient([noContent()]);
  await http.send(request);
  expectRequest(calls[0], operationId);
}

describe('requests', () => {
  it('that follow the contract are accepted', async () => {
    await check(START, 'startRide');
    await check(LIST, 'listRides');
    await check(LOGIN, 'loginUser');
  });

  it.each<[string, HttpRequest, string, RegExp]>([
    ['another path', { ...START, path: '/api/rides/trips' }, 'startRide', /is not startRide/],
    ['another method', { ...START, method: 'PATCH' }, 'startRide', /is not startRide/],
    ['an unknown operation', START, 'startTrip', /no operation startTrip/],
    ['a path without its service', { ...START, path: '/rides' }, 'startRide', /not under \/api/],
    ['an invalid id in the path', { method: 'GET', path: '/api/rides/rides/res-1' }, 'getRide', /path parameter rideId.*pattern/],
    ['an unknown query parameter', { ...LIST, query: { state: 'ACTIVE' } }, 'listRides', /unknown query parameter state/],
    ['a status that does not exist', { ...LIST, query: { status: ['ACTIVE', 'PAUSED'] } }, 'listRides', /query parameter status/],
    ['a limit out of range', { ...LIST, query: { limit: 500 } }, 'listRides', /limit.*200/],
    ['no Idempotency-Key', { ...START, idempotencyKey: undefined }, 'startRide', /missing header parameter Idempotency-Key/],
    ['an Idempotency-Key that is not a UUID', { ...START, idempotencyKey: 'key-1' }, 'startRide', /Idempotency-Key.*uuid/],
    ['an unknown field in the body', { ...START, body: { vehicleId: 'veh-1', zoneId: 'x' } }, 'startRide', /body:.*zoneId/],
    ['a missing field in the body', { ...START, body: {} }, 'startRide', /body:.*vehicleId/],
    ['no body when it is required', { ...START, body: undefined }, 'startRide', /body is missing/],
    ['a body the contract does not declare', { method: 'DELETE', path: '/api/identity/auth/me', body: {} }, 'deleteCurrentUser', /declares no body/],
    ['the token in a public operation', { ...LOGIN, anonymous: false }, 'loginUser', /sent to a public operation/],
    ['no token in a private operation', { ...LIST, anonymous: true }, 'listRides', /Authorization is missing/],
  ])('with %s are rejected', async (_name, request, operationId, message) => {
    await expect(check(request, operationId)).rejects.toThrow(message);
  });
});

describe('requests that the http client never sends, but another one could', () => {
  /** Una petición correcta a la que se le cambia la dirección o alguna cabecera. */
  const listRides = (search: string, headers: Record<string, string | undefined> = {}): Call => {
    const valid = { Accept: 'application/json', Authorization: 'Bearer the-token', 'X-Correlation-Id': KEY };
    const sent = Object.entries({ ...valid, ...headers }).filter(([, value]) => value !== undefined);
    return { url: `/api/rides/rides${search}`, init: { method: 'GET', headers: Object.fromEntries(sent) as Record<string, string> } };
  };

  it('are accepted when they are correct', () => {
    expect(() => expectRequest(listRides('?status=ACTIVE'), 'listRides')).not.toThrow();
  });

  it.each<[string, Call, RegExp]>([
    ['a repeated query parameter', listRides('?status=PAUSED&status=ACTIVE'), /repeated query parameter status/],
    ['an empty query parameter', listRides('?cursor='), /empty query parameter cursor/],
    ['no X-Correlation-Id', listRides('', { 'X-Correlation-Id': undefined }), /missing header parameter X-Correlation-Id/],
    ['a token that is not there', listRides('', { Authorization: 'Bearer undefined' }), /Authorization is missing/],
    ['an empty token', listRides('', { Authorization: 'Bearer ' }), /Authorization is missing/],
  ])('with %s are rejected', (_name, call, message) => {
    expect(() => expectRequest(call, 'listRides')).toThrow(message);
  });
});

describe('responses', () => {
  it.each<[string, () => void, RegExp]>([
    ['an unknown field', () => expectResponse('zones', 'getZone', 200, { ...zone(), colour: 'red' }), /colour/],
    ['an unknown field in a page', () => expectResponse('rides', 'listRides', 200, { ...page([]), total: 3 }), /total/],
    ['an unknown field in an item of a page', () => expectResponse('availability', 'listVehicleAvailability', 200, page([{ ...vehicle(), battery: 3 }])), /battery/],
    ['an unknown field in a problem', () => expectResponse('rides', 'startRide', 409, problemBody(409, 'active-ride-exists', { rideId: 'ride-1' })), /rideId/],
    ['a badly formed id in a problem', () => expectResponse('rides', 'startRide', 409, problemBody(409, 'active-ride-exists', { existingRideId: 'r1' })), /existingRideId/],
    ['a problem that says another status', () => expectResponse('rides', 'startRide', 409, problemBody(400, 'active-ride-exists')), /body\.status is 400/],
    ['a problem nobody has declared', () => expectResponse('rides', 'startRide', 409, problemBody(409, 'made-up')), /does not declare \/problems\/made-up/],
    ['a problem of another service', () => expectResponse('rides', 'startRide', 409, problemBody(409, 'email-already-registered')), /does not declare/],
    ['a problem of another operation', () => expectResponse('identity', 'loginUser', 401, problemBody(401, 'unauthorized')), /does not declare/],
    ['a problem without the data of its type', () => expectResponse('rides', 'startRide', 409, problemBody(409, 'vehicle-not-available')), /vehicleId/],
    ['a transition without its state', () => expectResponse('reservations', 'cancelReservation', 409, problemBody(409, 'invalid-state-transition')), /currentState/],
    ['a wrong type where the contract gives no list', () => expectResponse('rides', 'getRide', 404, problemBody(404, 'last-admin')), /does not declare/],
    ['a ride that is active and finished', () => expectResponse('rides', 'getRide', 200, { ...activeRide(), durationSeconds: 3 }), /durationSeconds/],
    ['a status the contract does not have', () => expectResponse('zones', 'listZones', 418, {}), /no response 418/],
    ['a body in a 204', () => expectResponse('profiles', 'deleteMyProfile', 204, {}), /declares no body/],
  ])('with %s are rejected', (_name, validate, message) => {
    expect(validate).toThrow(message);
  });
});

describe('contract files', () => {
  it('a missing file is reported with its path and the reason', () => {
    expect(() => new ContractFiles('/nowhere').load('openapi/rides.yaml')).toThrow(
      /Contract file not found: \/nowhere\/openapi\/rides\.yaml.*need the whole repository/,
    );
    expect(() => expectResponse('payments', 'pay', 200)).toThrow(/Contract file not found/);
  });
});
