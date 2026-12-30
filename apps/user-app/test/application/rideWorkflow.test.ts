/** Empezar y terminar un viaje: qué pasa cuando ya había uno, cuando se pierde la respuesta y cuando se sale a mitad. */
import { describe, expect, it, vi } from 'vitest';
import { CancelledError, UserFacingError } from '../../src/application/apiError';
import { settle } from '../doubles';
import { activeReservation, activeRide, finishedRide, page, USER_ID } from '../fixtures';
import { after, failure, timeout, tripWorld } from './tripDoubles';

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

describe('leaving the screen while a ride starts', () => {
  /** La petición se corta al salir, pero el servicio la había recibido. */
  function leaveHalfway() {
    const world = tripWorld();
    const screen = new AbortController();
    world.rides.start.mockImplementation(
      () => new Promise((_resolve, reject) => screen.signal.addEventListener('abort', () => reject(new CancelledError()))),
    );
    const start = world.rideWorkflow.start(USER_ID, RIDE, { signal: screen.signal });
    return { ...world, leave: () => screen.abort(), start };
  }

  it('the ride is expected from the first moment until it can no longer appear, and only by that person', async () => {
    const { start, leave, expected, time } = leaveHalfway();
    expect(expected.isExpectedBy(USER_ID)).toBe(true);

    leave();
    await expect(start).rejects.toThrow(CancelledError);

    expect([expected.isExpectedBy(USER_ID), expected.isExpectedBy('usr-0008')]).toEqual([true, false]);
    expect(time.pendingTasks()).toBe(0);
    await time.advance(20_000);
    expect(expected.isExpectedBy(USER_ID)).toBe(false);
  });

  it('whereabouts insists until the ride appears', async () => {
    const { start, leave, expected, rides, time } = leaveHalfway();
    leave();
    await expect(start).rejects.toThrow(CancelledError);
    rides.list.mockResolvedValueOnce(page([])).mockResolvedValueOnce(page([])).mockResolvedValue(page([activeRide()]));

    expect(await after(time, 1500, expected.whereabouts(USER_ID))).toEqual({ kind: 'riding', ride: activeRide() });
    expect(expected.isExpectedBy(USER_ID)).toBe(false);
  });

  it('whereabouts asks only once when nothing is expected, and stops when its screen is left', async () => {
    const idle = tripWorld();
    expect(await idle.expected.whereabouts(USER_ID)).toEqual({ kind: 'none' });
    expect(idle.rides.list).toHaveBeenCalledTimes(1);

    const { start, leave, expected, time } = leaveHalfway();
    leave();
    await expect(start).rejects.toThrow(CancelledError);
    const arrival = new AbortController();
    const search = expected.whereabouts(USER_ID, { signal: arrival.signal });
    await settle();
    arrival.abort();

    await expect(search).rejects.toThrow(CancelledError);
    expect(time.pendingTasks()).toBe(0);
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
