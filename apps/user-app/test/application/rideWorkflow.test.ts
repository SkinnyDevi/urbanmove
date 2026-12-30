/** Empezar y terminar un viaje: qué pasa cuando ya había uno, cuando se pierde la respuesta y cuando se sale a mitad. */
import { describe, expect, it, vi } from 'vitest';
import { CancelledError, UserFacingError } from '../../src/application/apiError';
import { activeReservation, activeRide, finishedRide, page, USER_ID } from '../fixtures';
import { after, failure, leaveDuring, refusedAfterACut, timeout, tripWorld, untilAborted } from './tripDoubles';

const RIDE = { vehicleId: 'veh-0042' };
const riding = (ride = activeRide()) => ({ kind: 'trip', trip: { kind: 'riding', ride } });

describe('starting a ride', () => {
  it('starts it from the reservation and notes it', async () => {
    const { rideWorkflow, rides, trips, expected } = tripWorld();
    const { signal } = new AbortController();
    const ride = { vehicleId: 'veh-0042', reservationId: 'res-0123' };

    const result = await rideWorkflow.start(USER_ID, ride, { signal });

    expect(result).toEqual(riding());
    expect(rides.start).toHaveBeenCalledWith(ride, 'key-1', { signal });
    expect(trips.known()).toEqual({ kind: 'riding', ride: activeRide() });
    expect(expected.isExpectedBy(USER_ID)).toBe(false);
  });

  it('active-ride-exists leads to the ride of existingRideId without searching the list', async () => {
    const { rideWorkflow, rides, trips } = tripWorld();
    const other = activeRide({ rideId: 'ride-9', vehicleId: 'veh-9' });
    rides.start.mockRejectedValue(failure(409, 'active-ride-exists', { existingRideId: 'ride-9' }));
    rides.byId.mockResolvedValue(other);

    expect(await rideWorkflow.start(USER_ID, RIDE)).toEqual(riding(other));
    expect(rides.byId.mock.calls.map(([id]) => id)).toEqual(['ride-9']);
    expect(rides.list).not.toHaveBeenCalled();
    expect(trips.known()).toEqual({ kind: 'riding', ride: other });
  });

  it('active-ride-exists without id waits for the list to show the ride', async () => {
    const { rideWorkflow, rides, time } = tripWorld();
    rides.start.mockRejectedValue(failure(409, 'active-ride-exists'));
    rides.list.mockResolvedValueOnce(page([])).mockResolvedValue(page([activeRide()]));

    expect(await after(time, 500, rideWorkflow.start(USER_ID, RIDE))).toEqual(riding());
  });

  it('active-ride-exists with a ride nobody finds is not taken for having none', async () => {
    const { rideWorkflow, rides, time } = tripWorld();
    const error = failure(409, 'active-ride-exists');
    rides.start.mockRejectedValue(error);

    expect(await after(time, 3500, rideWorkflow.start(USER_ID, RIDE))).toEqual({ kind: 'unknown', error });
  });

  it.each([
    ['a lost answer', timeout()],
    ['a 503', failure(503, 'dependency-unavailable')],
    ['concurrent-update', failure(409, 'concurrent-update')],
  ])('after %s finds the ride that did start', async (_name, error) => {
    const { rideWorkflow, rides, time } = tripWorld();
    const onDoubt = vi.fn();
    rides.start.mockRejectedValue(error);
    rides.list.mockResolvedValueOnce(page([])).mockResolvedValue(page([activeRide()]));

    expect(await after(time, 500, rideWorkflow.start(USER_ID, RIDE, { onDoubt }))).toEqual(riding());
    expect(onDoubt).toHaveBeenCalledTimes(1);
    expect(time.pendingTasks()).toBe(0);
  });

  it('keeps looking for as long as the service may take to create it after the client gave up', async () => {
    const { rideWorkflow, rides, reservations, time } = tripWorld();
    const reserved = activeReservation();
    const createdAt = time.now().getTime() + 17_000;
    rides.start.mockRejectedValue(timeout());
    rides.list.mockImplementation(async () => page(time.now().getTime() >= createdAt ? [activeRide()] : []));
    reservations.list.mockResolvedValue(page([reserved]));

    // La reserva sigue ACTIVE entretanto, y encontrarla no es haber encontrado el viaje.
    expect(await after(time, 20_000, rideWorkflow.start(USER_ID, { ...RIDE, reservationId: 'res-0123' }))).toEqual(riding());
  });

  it('only when it can no longer appear says that it failed, with the error of the service', async () => {
    const { rideWorkflow, rides, time, expected } = tripWorld();
    const error = timeout();
    const onEnd = vi.fn();
    rides.start.mockRejectedValue(error);

    const start = rideWorkflow.start(USER_ID, RIDE).then(onEnd);
    await time.advance(19_999);
    expect(onEnd).not.toHaveBeenCalled();
    expect(expected.isExpectedBy(USER_ID)).toBe(true);
    await time.advance(3001);
    await start;

    expect(onEnd).toHaveBeenCalledWith({ kind: 'refused', error });
    expect(expected.isExpectedBy(USER_ID)).toBe(false);
  });

  it('does not wait that long when the service did answer, unless an earlier attempt was cut', async () => {
    const quick = tripWorld();
    const error = failure(503, 'dependency-unavailable');
    quick.rides.start.mockRejectedValue(error);
    expect(await after(quick.time, 6500, quick.rideWorkflow.start(USER_ID, RIDE))).toEqual({ kind: 'refused', error });

    const slow = tripWorld();
    slow.rides.start.mockImplementation(() => new Promise((_resolve, reject) => slow.time.after(3300, () => reject(error))));
    void slow.rideWorkflow.start(USER_ID, RIDE);
    await slow.time.advance(3300 + 19_000);
    expect(slow.expected.isExpectedBy(USER_ID)).toBe(true);
  });

  it('if the search fails too, the result is unknown and the ride is still expected', async () => {
    const { rideWorkflow, rides, expected } = tripWorld();
    const error = timeout();
    rides.start.mockRejectedValue(error);
    rides.list.mockRejectedValue(timeout());

    expect(await rideWorkflow.start(USER_ID, RIDE)).toEqual({ kind: 'unknown', error });
    expect(expected.isExpectedBy(USER_ID)).toBe(true);
  });

  it('vehicle-not-available because an earlier attempt of the same person took it leads to that ride', async () => {
    const { rideWorkflow, rides } = tripWorld();
    rides.start.mockRejectedValue(failure(409, 'vehicle-not-available', { currentState: 'IN_USE' }));
    rides.list.mockResolvedValue(page([activeRide()]));

    expect(await rideWorkflow.start(USER_ID, RIDE)).toEqual(riding());
  });

  it.each([
    ['another vehicle', async () => page([activeRide({ vehicleId: 'veh-9' })])],
    ['an unknown one, because the search fails', async () => Promise.reject(timeout())],
  ])('vehicle-not-available stays so if the person is riding %s', async (_name, list) => {
    const { rideWorkflow, rides } = tripWorld();
    const error = failure(409, 'vehicle-not-available');
    rides.start.mockRejectedValue(error);
    rides.list.mockImplementation(list);
    rides.byId.mockResolvedValue(activeRide({ vehicleId: 'veh-9' }));

    expect(await rideWorkflow.start(USER_ID, RIDE)).toEqual({ kind: 'refused', error });
  });

  it.each(['vehicle-not-available', 'invalid-state-transition'])(
    '%s after an attempt that was cut waits for the list to show the ride before saying it',
    async (slug) => {
      const { rideWorkflow, rides, time } = tripWorld();
      const listedAt = time.now().getTime() + 7000;
      const onDoubt = vi.fn();
      rides.start.mockImplementation(refusedAfterACut(time, slug));
      rides.list.mockImplementation(async () => page(time.now().getTime() >= listedAt ? [activeRide()] : []));

      expect(await after(time, 10_000, rideWorkflow.start(USER_ID, RIDE, { onDoubt }))).toEqual(riding());
      expect(onDoubt).toHaveBeenCalledTimes(1);
    },
  );

  it('vehicle-not-available after an attempt that was cut is true if no ride appears', async () => {
    const { fleet, rideWorkflow, rides, time } = tripWorld();
    rides.start.mockImplementation(refusedAfterACut(time, 'vehicle-not-available'));

    const result = await after(time, 11_000, rideWorkflow.start(USER_ID, RIDE));

    expect(result).toMatchObject({ kind: 'refused', error: { problem: { kind: 'vehicle-not-available' } } });
    expect((await fleet.search({})).items).toEqual([]);
  });

  it('vehicle-not-available after an attempt that was cut is unknown if it cannot be checked', async () => {
    const { rideWorkflow, rides, time } = tripWorld();
    rides.start.mockImplementation(refusedAfterACut(time, 'vehicle-not-available'));
    rides.list.mockRejectedValue(timeout());

    expect(await after(time, 4000, rideWorkflow.start(USER_ID, RIDE))).toMatchObject({ kind: 'unknown' });
  });

  it('vehicle-not-available at once is said at once', async () => {
    const { rideWorkflow, rides } = tripWorld();
    const onDoubt = vi.fn();
    rides.start.mockRejectedValue(failure(409, 'vehicle-not-available'));

    expect(await rideWorkflow.start(USER_ID, RIDE, { onDoubt })).toMatchObject({ kind: 'refused' });
    expect(onDoubt).not.toHaveBeenCalled();
    expect(rides.list).toHaveBeenCalledTimes(1);
  });

  it('invalid-state-transition because an earlier attempt used the reservation leads to that ride', async () => {
    const { rideWorkflow, rides } = tripWorld();
    rides.start.mockRejectedValue(failure(409, 'invalid-state-transition', { currentState: 'CONVERTED' }));
    rides.list.mockResolvedValue(page([activeRide()]));

    expect(await rideWorkflow.start(USER_ID, { ...RIDE, reservationId: 'res-0123' })).toEqual(riding());
  });

  it('a repeated key that answers with a finished ride does not pass for a new one', async () => {
    const { rideWorkflow, rides, trips } = tripWorld();
    rides.start.mockResolvedValue(finishedRide());

    await expect(rideWorkflow.start(USER_ID, RIDE)).rejects.toThrow(UserFacingError);
    expect(trips.known()).toEqual({ kind: 'none' });
  });

  it('a new key is used if the one kept from a doubtful failure brings back a finished ride', async () => {
    const { rideWorkflow, rides, time } = tripWorld();
    rides.start.mockRejectedValueOnce(timeout());
    await after(time, 30_000, rideWorkflow.start(USER_ID, RIDE));
    rides.start.mockImplementation(async (_ride, key) => (key === 'key-1' ? finishedRide() : activeRide({ rideId: 'ride-9' })));

    expect(await rideWorkflow.start(USER_ID, RIDE)).toEqual(riding(activeRide({ rideId: 'ride-9' })));
  });

  it('after a doubtful failure, repeating it reuses the key', async () => {
    const { rideWorkflow, rides, time } = tripWorld();
    rides.start.mockRejectedValueOnce(timeout());

    await after(time, 23_000, rideWorkflow.start(USER_ID, RIDE));
    await rideWorkflow.start(USER_ID, RIDE);

    expect(rides.start.mock.calls.map(([, key]) => key)).toEqual(['key-1', 'key-1']);
  });
});

describe('leaving the screen while it looks for the ride', () => {
  it.each([
    ['a lost answer', timeout(), 'list'],
    ['active-ride-exists', failure(409, 'active-ride-exists', { existingRideId: 'ride-9' }), 'byId'],
    ['vehicle-not-available', failure(409, 'vehicle-not-available'), 'list'],
  ] as const)('after %s cancels the search, which is not a result', async (_name, error, search) => {
    const { rideWorkflow, rides } = tripWorld();
    rides.start.mockRejectedValue(error);
    rides[search].mockImplementation(untilAborted);

    await expect(leaveDuring((signal) => rideWorkflow.start(USER_ID, RIDE, { signal }))).rejects.toThrow(CancelledError);
  });

  it('while it checks whether it finished, cancels it too', async () => {
    const { rideWorkflow, rides } = tripWorld();
    rides.finish.mockRejectedValue(timeout());
    rides.byId.mockImplementation(untilAborted);
    const end = { rideId: 'ride-0456', destinationZoneId: 'tafira' };

    await expect(leaveDuring((signal) => rideWorkflow.finish(end, { signal }))).rejects.toThrow(CancelledError);
  });
});

describe('the idempotency key after a lost answer', () => {
  const keysOf = (calls: ReadonlyArray<readonly unknown[]>) => calls.map(([, key]) => key);

  it('is another one for another vehicle, and for the same vehicle with another reservation', async () => {
    const { rideWorkflow, rides, time } = tripWorld();
    rides.start.mockRejectedValue(timeout());

    for (const ride of [{ vehicleId: 'veh-1' }, { vehicleId: 'veh-2' }, { vehicleId: 'veh-2', reservationId: 'res-1' }]) {
      await after(time, 23_000, rideWorkflow.start(USER_ID, ride));
    }

    expect(keysOf(rides.start.mock.calls)).toEqual(['key-1', 'key-2', 'key-3']);
  });

  it('is another one if the zone or the distance of the finish are corrected, and the same if they are not', async () => {
    const { rideWorkflow, rides, time } = tripWorld();
    const end = { rideId: 'ride-0456', destinationZoneId: 'tafira' };
    rides.finish.mockRejectedValue(timeout());

    for (const sent of [end, end, { ...end, destinationZoneId: 'mesa-y-lopez' }, { ...end, distanceKm: 6.4 }]) {
      await expect(after(time, 4000, rideWorkflow.finish(sent))).rejects.toThrow();
    }

    expect(keysOf(rides.finish.mock.calls)).toEqual(['key-1', 'key-1', 'key-2', 'key-3']);
  });
});

describe('finishing a ride', () => {
  const END = { rideId: 'ride-0456', destinationZoneId: 'mesa-y-lopez', distanceKm: 6.4 };

  function ridingWorld() {
    const world = tripWorld();
    world.trips.record({ kind: 'riding', ride: activeRide() });
    return world;
  }

  it('sends the zone and the distance, and the ride is no longer the active one', async () => {
    const { rideWorkflow, rides, trips } = ridingWorld();
    rides.finish.mockResolvedValue(finishedRide());

    await rideWorkflow.finish(END);

    expect(rides.finish.mock.calls[0].slice(0, 2)).toEqual([END, 'key-1']);
    expect(trips.known()).toEqual({ kind: 'none' });
  });

  it('a ride that was already finished is a success, without asking again', async () => {
    const { rideWorkflow, rides, trips } = ridingWorld();
    rides.finish.mockRejectedValue(failure(409, 'invalid-state-transition', { currentState: 'FINISHED', action: 'FINISH' }));

    await rideWorkflow.finish(END);

    expect(rides.byId).not.toHaveBeenCalled();
    expect(trips.known()).toEqual({ kind: 'none' });
  });

  it.each([
    ['the answer is lost', timeout()],
    ['another request got there first', failure(409, 'concurrent-update')],
  ])('if %s, reads the ride until it is finished', async (_name, error) => {
    const { rideWorkflow, rides, trips, time } = ridingWorld();
    rides.finish.mockRejectedValue(error);
    rides.byId.mockResolvedValueOnce(activeRide()).mockResolvedValue(finishedRide());

    await after(time, 500, rideWorkflow.finish(END));

    expect(trips.known()).toEqual({ kind: 'none' });
  });

  it.each([
    ['the ride is still active', async () => activeRide()],
    ['the ride cannot be read', async () => Promise.reject(failure(500, 'internal'))],
  ])('fails with the error of the finish if %s, and the ride stays', async (_name, byId) => {
    const { rideWorkflow, rides, trips, time } = ridingWorld();
    const error = timeout();
    rides.finish.mockRejectedValue(error);
    rides.byId.mockImplementation(byId);

    await expect(after(time, 3500, rideWorkflow.finish(END))).rejects.toBe(error);
    expect(trips.known().kind).toBe('riding');
  });

  it('a rejected zone is reported without looking for anything', async () => {
    const { rideWorkflow, rides } = ridingWorld();
    const error = failure(400, 'validation', { errors: [{ field: 'destinationZoneId', message: 'unknown zone' }] });
    rides.finish.mockRejectedValue(error);

    await expect(rideWorkflow.finish(END)).rejects.toBe(error);
    expect(rides.byId).not.toHaveBeenCalled();
  });
});
