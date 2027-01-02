/** Las fixtures y los problemas que usan los demás tests son respuestas posibles según los contratos. */
import { describe, it } from 'vitest';
import {
  account,
  activeReservation,
  activeRide,
  activityEvent,
  cancelledReservation,
  convertedReservation,
  expiredReservation,
  finishedRide,
  incidents,
  loginResult,
  page,
  problemBody,
  profile,
  USER_ID,
  vehicle,
  zone,
} from '../fixtures';
import { expectResponse } from './openapi';

type Case = [service: string, operationId: string, status: number, body?: unknown];

const RESPONSES: Case[] = [
  ['zones', 'listZones', 200, { items: [zone()] }],
  ['zones', 'getZone', 200, zone()],
  ['availability', 'listVehicleAvailability', 200, page([vehicle()], 'next')],
  ['availability', 'getVehicleAvailability', 200, vehicle()],
  ['reservations', 'createReservation', 201, activeReservation()],
  ['reservations', 'createReservation', 200, expiredReservation()],
  ['reservations', 'getReservation', 200, convertedReservation()],
  ['reservations', 'cancelReservation', 200, cancelledReservation()],
  ['reservations', 'listReservations', 200, page([activeReservation(), cancelledReservation(), expiredReservation(), convertedReservation()])],
  ['rides', 'startRide', 201, activeRide()],
  ['rides', 'startRide', 200, finishedRide()],
  ['rides', 'finishRide', 200, finishedRide()],
  ['rides', 'listRides', 200, page([activeRide(), finishedRide()], 'next')],
  ['identity', 'registerUser', 201, account()],
  ['identity', 'loginUser', 200, loginResult()],
  ['identity', 'listUsers', 200, page([account({ roles: ['user', 'admin'] })])],
  ['identity', 'deleteCurrentUser', 204],
  ['profiles', 'getMyProfile', 200, profile()],
  ['profiles', 'updateMyProfile', 200, profile({ phone: null, preferredVehicleType: null, homeZoneId: null })],
  ['profiles', 'deleteMyProfile', 204],
  ['history', 'getUserHistory', 200, { ...page([activityEvent(), activityEvent({ vehicleId: null, userId: null, zoneId: null })]), userId: USER_ID }],
  ['incidents', 'listIncidents', 200, page(Object.values(incidents).map((build) => build()))],
  ['incidents', 'reportIncident', 201, incidents.open()],
  ['incidents', 'getIncident', 200, incidents.resolved()],
];

const PROBLEMS: Array<[service: string, operationId: string, status: number, slug: string, extra?: Record<string, unknown>]> = [
  ['identity', 'loginUser', 401, 'invalid-credentials'],
  ['identity', 'registerUser', 400, 'validation', { errors: [{ field: 'email', message: 'must be a valid email address' }] }],
  ['identity', 'registerUser', 409, 'email-already-registered'],
  ['identity', 'registerUser', 409, 'idempotency-key-reused'],
  ['identity', 'deleteCurrentUser', 409, 'last-admin'],
  ['profiles', 'getMyProfile', 401, 'unauthorized'],
  ['profiles', 'getMyProfile', 404, 'not-found'],
  ['profiles', 'updateMyProfile', 409, 'concurrent-update'],
  ['reservations', 'createReservation', 409, 'active-reservation-exists', { existingReservationId: 'res-0123' }],
  ['reservations', 'createReservation', 409, 'active-reservation-exists'],
  ['reservations', 'createReservation', 409, 'vehicle-not-available', { vehicleId: 'veh-0042', currentState: 'RESERVED' }],
  ['reservations', 'createReservation', 503, 'dependency-unavailable'],
  ['reservations', 'cancelReservation', 409, 'invalid-state-transition', { currentState: 'EXPIRED', action: 'CANCEL' }],
  ['reservations', 'getReservation', 403, 'forbidden'],
  ['rides', 'startRide', 409, 'active-ride-exists', { existingRideId: 'ride-0456' }],
  ['rides', 'startRide', 409, 'active-ride-exists'],
  ['rides', 'startRide', 409, 'vehicle-not-available', { vehicleId: 'veh-0042' }],
  ['incidents', 'reportIncident', 404, 'not-found'],
];

describe('fixtures', () => {
  it.each(RESPONSES)('%s %s %i', (service, operationId, status, body) => {
    expectResponse(service, operationId, status, body);
  });

  it.each(PROBLEMS)('%s %s %i %s', (service, operationId, status, slug, extra) => {
    expectResponse(service, operationId, status, problemBody(status, slug, extra));
  });
});
