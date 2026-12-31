/** Lo que se pidió y quizá exista: cuánto se espera y para quién, sobre todo si se sale de la pantalla a mitad. */
import { describe, expect, it } from 'vitest';
import { CancelledError } from '../../src/application/apiError';
import { ManualTime, settle } from '../doubles';
import { activeRide, NOW, page, USER_ID } from '../fixtures';
import { after, failure, tripWorld } from './tripDoubles';

describe('leaving the screen while a ride starts', () => {
  /** La petición se corta al salir, pero el servicio la había recibido. */
  function leaveHalfway() {
    const world = tripWorld();
    const screen = new AbortController();
    world.rides.start.mockImplementation(
      () => new Promise((_resolve, reject) => screen.signal.addEventListener('abort', () => reject(new CancelledError()))),
    );
    const start = world.rideWorkflow.start(USER_ID, { vehicleId: 'veh-0042' }, { signal: screen.signal });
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

describe('how long it is expected', () => {
  it('after leaving halfway, twenty seconds: the service may not have answered yet', async () => {
    const { expected, rides, rideWorkflow, time } = tripWorld();
    rides.start.mockRejectedValue(new CancelledError());

    await expect(rideWorkflow.start(USER_ID, { vehicleId: 'veh-0042' })).rejects.toThrow(CancelledError);

    await time.advance(19_999);
    expect(expected.isExpectedBy(USER_ID)).toBe(true);
    await time.advance(1);
    expect(expected.isExpectedBy(USER_ID)).toBe(false);
  });

  it('after a quick answer, four seconds: what the list takes to show it', async () => {
    const { rides, rideWorkflow, time } = tripWorld();
    const listedAt = time.now().getTime() + 3500;
    rides.start.mockRejectedValue(failure(409, 'concurrent-update'));
    rides.list.mockImplementation(async () => page(time.now().getTime() >= listedAt ? [activeRide()] : []));

    expect(await after(time, 7000, rideWorkflow.start(USER_ID, { vehicleId: 'veh-0042' }))).toMatchObject({ kind: 'trip' });
  });
});

describe('reloading the page while a ride starts', () => {
  const RIDE = { vehicleId: 'veh-0042' };
  const inSeconds = (seconds: number) => new Date(NOW.getTime() + seconds * 1000);

  /** Lo que queda guardado si se recarga con la petición en marcha: ya no hay nadie que la dé por terminada. */
  function reloadedAt(now: Date, isSynchronized = true) {
    const before = tripWorld();
    before.rides.start.mockReturnValue(new Promise(() => undefined));
    void before.rideWorkflow.start(USER_ID, RIDE);
    return tripWorld({ pending: before.pending, time: new ManualTime(now, isSynchronized) });
  }

  it('the new app still expects it, for as long as its attempts and a late creation may take', () => {
    expect(reloadedAt(inSeconds(39.999)).expected.isExpectedBy(USER_ID)).toBe(true);
    expect(reloadedAt(inSeconds(40)).expected.isExpectedBy(USER_ID)).toBe(false);
    expect(reloadedAt(inSeconds(1)).expected.isExpectedBy('usr-0008')).toBe(false);
  });

  it('the new app insists until the ride appears, and then expects nothing else', async () => {
    const { expected, pending, rides, time } = reloadedAt(inSeconds(1));
    rides.list.mockImplementation(async () => page(time.now() >= inSeconds(9) ? [activeRide()] : []));

    expect(await after(time, 12_000, expected.whereabouts(USER_ID))).toEqual({ kind: 'riding', ride: activeRide() });
    expect(pending.load(USER_ID)).toBeNull();
  });

  it('what another person asks for meanwhile does not make the app forget it', async () => {
    const { expected } = reloadedAt(inSeconds(1));

    await expected.track('usr-0008', 'reserved', () => Promise.resolve());

    expect(expected.isExpectedBy(USER_ID)).toBe(true);
  });

  it('what another person finds out does not make the app forget it', async () => {
    const { expected } = reloadedAt(inSeconds(1));

    await expected.whereabouts('usr-0008');

    expect(expected.isExpectedBy(USER_ID)).toBe(true);
  });

  it('a device whose clock is ahead does not take it for lost without looking for it', async () => {
    const { expected, pending, rides, time } = reloadedAt(inSeconds(3600), false);
    expect(expected.isExpectedBy(USER_ID)).toBe(true);

    expect(await after(time, 500, expected.whereabouts(USER_ID))).toEqual({ kind: 'none' });
    expect(rides.list).toHaveBeenCalledTimes(2);
    expect(pending.load(USER_ID)).toBeNull();
  });

  it.each([
    ['it starts', undefined],
    ['the service refuses it', failure(404, 'not-found')],
  ])('nothing is kept once %s', async (_name, error) => {
    const { pending, rides, rideWorkflow } = tripWorld();
    if (error) {
      rides.start.mockRejectedValue(error);
    }

    await rideWorkflow.start(USER_ID, RIDE);

    expect(pending.load(USER_ID)).toBeNull();
  });
});
