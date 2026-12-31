/** Lo que envían los flujos del trayecto de principio a fin, y los conflictos que saben resolver, según los contratos. */
import { describe, expect, it } from 'vitest';
import { ActiveTrip } from '../../src/application/activeTrip';
import { ExpectedTrip } from '../../src/application/expectedTrip';
import { FleetWorkflow } from '../../src/application/fleetWorkflow';
import { IdempotentActions } from '../../src/application/idempotentActions';
import { ReservationWorkflow } from '../../src/application/reservationWorkflow';
import { RideWorkflow } from '../../src/application/rideWorkflow';
import { VehicleClaims } from '../../src/application/vehicleClaims';
import { HttpAvailableVehicles, HttpReservations, HttpRides } from '../../src/infrastructure/tripApis';
import { httpClient, json, problem, type Reply } from '../doubles';
import { activeReservation, activeRide, cancelledReservation, finishedRide, problemBody, USER_ID } from '../fixtures';
import { expectRequest, expectResponse } from './openapi';

const KEY = '3b241101-e2bb-4255-8caf-4136c566a962';

function flows(replies: Reply[]) {
  const { http, calls, time } = httpClient(replies);
  const [reservations, rides] = [new HttpReservations(http), new HttpRides(http)];
  const actions = new IdempotentActions(() => KEY);
  const trips = new ActiveTrip({ rides, reservations, actions, scheduler: time });
  const fleet = new FleetWorkflow({ vehicles: new HttpAvailableVehicles(http), trips, clock: time });
  const pending = { load: () => null, save: () => undefined, clear: () => undefined };
  const expected = new ExpectedTrip({ trips, pending, clock: time, scheduler: time });
  const claims = new VehicleClaims({ trips, fleet, expected });
  const common = { claims, trips, actions, scheduler: time };
  return {
    calls,
    reservationFlow: new ReservationWorkflow({ reservations, clock: time, ...common }),
    rideFlow: new RideWorkflow({ rides, ...common }),
  };
}

describe('trip flows against the contracts', () => {
  it('reserve, start with the reservation and finish', async () => {
    const { calls, reservationFlow, rideFlow } = flows([json(201, activeReservation()), json(201, activeRide()), json(200, finishedRide())]);

    await reservationFlow.reserve(USER_ID, 'veh-0042');
    await rideFlow.start(USER_ID, { vehicleId: 'veh-0042', reservationId: 'res-0123' });
    await rideFlow.finish({ rideId: 'ride-0456', destinationZoneId: 'mesa-y-lopez' });

    ['createReservation', 'startRide', 'finishRide'].forEach((operation, index) => expectRequest(calls[index], operation));
    expect(calls).toHaveLength(3);
  });

  it.each([['Llueve'], [undefined]])('cancel with the reason %s', async (reason) => {
    const { calls, reservationFlow } = flows([json(200, cancelledReservation())]);

    await reservationFlow.cancel(activeReservation(), reason);

    expectRequest(calls[0], 'cancelReservation');
  });

  it('the conflict of an active reservation leads to it', async () => {
    const extra = { existingReservationId: 'res-0123' };
    expectResponse('reservations', 'createReservation', 409, problemBody(409, 'active-reservation-exists', extra));
    const { calls, reservationFlow } = flows([problem(409, 'active-reservation-exists', extra), json(200, activeReservation())]);

    const result = await reservationFlow.reserve(USER_ID, 'veh-0042');

    expect(result).toEqual({ kind: 'trip', trip: { kind: 'reserved', reservation: activeReservation() } });
    expectRequest(calls[1], 'getReservation');
  });

  it('the conflict of an active ride leads to it', async () => {
    const extra = { existingRideId: 'ride-0456' };
    expectResponse('rides', 'startRide', 409, problemBody(409, 'active-ride-exists', extra));
    const { calls, rideFlow } = flows([problem(409, 'active-ride-exists', extra), json(200, activeRide())]);

    const result = await rideFlow.start(USER_ID, { vehicleId: 'veh-0042' });

    expect(result).toEqual({ kind: 'trip', trip: { kind: 'riding', ride: activeRide() } });
    expectRequest(calls[1], 'getRide');
  });

  it.each([
    ['reservations', 'createReservation', 'vehicle-not-available', { vehicleId: 'veh-0042', currentState: 'RESERVED' }],
    ['rides', 'startRide', 'vehicle-not-available', { vehicleId: 'veh-0042', currentState: 'IN_USE' }],
    ['rides', 'startRide', 'invalid-state-transition', { currentState: 'EXPIRED', action: 'START_RIDE' }],
    ['rides', 'finishRide', 'invalid-state-transition', { currentState: 'FINISHED', action: 'FINISH_RIDE' }],
    ['reservations', 'cancelReservation', 'invalid-state-transition', { currentState: 'EXPIRED', action: 'CANCEL' }],
  ])('%s declares for %s the conflict %s that the flows resolve', (service, operation, slug, extra) => {
    expectResponse(service, operation, 409, problemBody(409, slug, extra));
  });
});
