/** Reservar, cancelar y saber cómo acaba la reserva: lo decide el servicio, no el reloj de la app. */
import { describe, expect, it, vi } from 'vitest';
import { CancelledError, UserFacingError } from '../../src/application/apiError';
import type { Closure } from '../../src/application/reservationWorkflow';
import {
  activeReservation,
  activeRide,
  cancelledReservation,
  convertedReservation,
  expiredReservation,
  finishedRide,
  page,
  USER_ID,
} from '../fixtures';
import { after, failure, leaveDuring, refusedAfterACut, timeout, tripWorld, untilAborted } from './tripDoubles';

const TEN_MINUTES = 600_000;
const reserved = (reservation = activeReservation()) => ({ kind: 'trip', trip: { kind: 'reserved', reservation } });

function reservedWorld() {
  const world = tripWorld();
  world.trips.record({ kind: 'reserved', reservation: activeReservation() });
  return world;
}

type World = ReturnType<typeof tripWorld>;

describe('reserving', () => {
  it('creates it with an idempotency key and notes it', async () => {
    const { reservationWorkflow, reservations, trips } = tripWorld();
    const { signal } = new AbortController();

    expect(await reservationWorkflow.reserve(USER_ID, 'veh-0042', { signal })).toEqual(reserved());
    expect(reservations.create).toHaveBeenCalledWith('veh-0042', 'key-1', { signal });
    expect(trips.known()).toEqual({ kind: 'reserved', reservation: activeReservation() });
  });

  it('active-reservation-exists leads to the one of existingReservationId', async () => {
    const { reservationWorkflow, reservations } = tripWorld();
    const other = activeReservation({ reservationId: 'res-9', vehicleId: 'veh-9' });
    reservations.create.mockRejectedValue(failure(409, 'active-reservation-exists', { existingReservationId: 'res-9' }));
    reservations.byId.mockResolvedValue(other);

    expect(await reservationWorkflow.reserve(USER_ID, 'veh-0042')).toEqual(reserved(other));
    expect(reservations.byId.mock.calls.map(([id]) => id)).toEqual(['res-9']);
  });

  it('active-reservation-exists without id waits for the list to show it', async () => {
    const { reservationWorkflow, reservations, time } = tripWorld();
    reservations.create.mockRejectedValue(failure(409, 'active-reservation-exists'));
    reservations.list.mockResolvedValueOnce(page([])).mockResolvedValue(page([activeReservation()]));

    expect(await after(time, 500, reservationWorkflow.reserve(USER_ID, 'veh-0042'))).toEqual(reserved());
  });

  it.each([
    ['a lost answer', timeout()],
    ['concurrent-update', failure(409, 'concurrent-update')],
  ])('after %s finds the reservation that was made', async (_name, error) => {
    const { reservationWorkflow, reservations, time } = tripWorld();
    reservations.create.mockRejectedValue(error);
    reservations.list.mockResolvedValueOnce(page([])).mockResolvedValue(page([activeReservation()]));

    expect(await after(time, 500, reservationWorkflow.reserve(USER_ID, 'veh-0042'))).toEqual(reserved());
  });

  it('vehicle-not-available after an attempt that was cut waits for the list to show the reservation before saying it', async () => {
    const { reservationWorkflow, reservations, time } = tripWorld();
    const listedAt = time.now().getTime() + 3000;
    reservations.create.mockImplementation(refusedAfterACut('vehicle-not-available'));
    reservations.list.mockImplementation(async () => page(time.now().getTime() >= listedAt ? [activeReservation()] : []));

    const result = await after(time, 6500, reservationWorkflow.reserve(USER_ID, 'veh-0042'));

    expect(result).toEqual({ kind: 'trip', trip: { kind: 'reserved', reservation: activeReservation() } });
  });

  it('a new key is used if the one kept from a doubtful failure brings back a cancelled reservation', async () => {
    const { reservationWorkflow, reservations, time } = tripWorld();
    reservations.create
      .mockRejectedValueOnce(timeout())
      .mockResolvedValueOnce(cancelledReservation())
      .mockResolvedValueOnce(activeReservation({ reservationId: 'res-new' }));

    await after(time, 23_000, reservationWorkflow.reserve(USER_ID, 'veh-0042'));

    expect(await reservationWorkflow.reserve(USER_ID, 'veh-0042')).toEqual(reserved(activeReservation({ reservationId: 'res-new' })));
    expect(reservations.create.mock.calls.map(([, key]) => key)).toEqual(['key-1', 'key-1', 'key-2']);
  });

  it('a reservation that comes back already closed does not pass for an active one', async () => {
    const { reservationWorkflow, reservations, trips } = tripWorld();
    reservations.create.mockResolvedValue(cancelledReservation());

    await expect(reservationWorkflow.reserve(USER_ID, 'veh-0042')).rejects.toThrow(UserFacingError);
    expect(trips.known()).toEqual({ kind: 'none' });
  });

  it('who wanted to reserve and turns out to be riding is led to the ride at once', async () => {
    const { reservationWorkflow, reservations, rides, time } = tripWorld();
    reservations.create.mockRejectedValue(timeout());
    rides.list.mockResolvedValue(page([activeRide()]));

    const result = await after(time, 0, reservationWorkflow.reserve(USER_ID, 'veh-0042'));

    expect(result).toEqual({ kind: 'trip', trip: { kind: 'riding', ride: activeRide() } });
  });

  it('another vehicle uses another key after a lost answer', async () => {
    const { reservationWorkflow, reservations, time } = tripWorld();
    reservations.create.mockRejectedValue(timeout());

    await after(time, 23_000, reservationWorkflow.reserve(USER_ID, 'veh-0042'));
    await after(time, 23_000, reservationWorkflow.reserve(USER_ID, 'veh-0050'));

    expect(reservations.create.mock.calls.map(([, key]) => key)).toEqual(['key-1', 'key-2']);
  });

  it('does not look for a ride first unless one is known', async () => {
    const { reservationWorkflow, rides } = reservedWorld();

    await reservationWorkflow.reserve(USER_ID, 'veh-0050');

    expect([rides.list, rides.byId].map((read) => read.mock.calls.length)).toEqual([0, 0]);
  });

  it('leaving while it confirms the known ride cancels it', async () => {
    const { reservationWorkflow, rides, trips } = tripWorld();
    trips.record({ kind: 'riding', ride: activeRide() });
    rides.byId.mockImplementation(untilAborted);

    await expect(leaveDuring((signal) => reservationWorkflow.reserve(USER_ID, 'veh-9', { signal }))).rejects.toThrow(CancelledError);
  });

  it('in the middle of a ride leads to it and reserves nothing', async () => {
    const { reservationWorkflow, reservations, trips } = tripWorld();
    trips.record({ kind: 'riding', ride: activeRide() });

    expect(await reservationWorkflow.reserve(USER_ID, 'veh-9')).toEqual({ kind: 'trip', trip: { kind: 'riding', ride: activeRide() } });
    expect(reservations.create).not.toHaveBeenCalled();
  });

  it('a ride that finished somewhere else does not prevent reserving', async () => {
    const { reservationWorkflow, rides, trips } = tripWorld();
    trips.record({ kind: 'riding', ride: activeRide() });
    rides.byId.mockResolvedValue(finishedRide());

    expect(await reservationWorkflow.reserve(USER_ID, 'veh-0042')).toEqual(reserved());
  });
});

describe('following a reservation until it closes', () => {
  it('asks nothing until the time is up, and then the service decides', async () => {
    const { reservationWorkflow, reservations, time } = reservedWorld();
    reservations.byId.mockResolvedValue(expiredReservation());
    const onClosed = vi.fn<(closure: Closure) => void>();

    void reservationWorkflow.whenClosed(activeReservation()).then(onClosed);
    await time.advance(TEN_MINUTES - 1);
    expect(reservations.byId).not.toHaveBeenCalled();
    await time.advance(1);

    expect(onClosed).toHaveBeenCalledWith({ kind: 'expired' });
  });

  it('while it is still ACTIVE, or the service fails, asks again leaving more and more time', async () => {
    const { reservationWorkflow, reservations, time } = reservedWorld();
    const askedAt: number[] = [];
    const start = time.now().getTime() + TEN_MINUTES;
    reservations.byId.mockImplementation(async () => {
      askedAt.push((time.now().getTime() - start) / 1000);
      if (askedAt.length === 2) {
        throw timeout();
      }
      return askedAt.length >= 8 ? expiredReservation() : activeReservation();
    });

    expect(await after(time, TEN_MINUTES + 60_000, reservationWorkflow.whenClosed(activeReservation()))).toEqual({ kind: 'expired' });
    // La novena, tras saber que ha caducado, es la que mira si hay otro trayecto en marcha.
    expect(askedAt.slice(0, 8)).toEqual([0, 1, 3, 7, 15, 30, 45, 60]);
    expect(time.pendingTasks()).toBe(0);
  });

  it('if the estimated time of the server is corrected on the way, asks soon after the real expiry', async () => {
    const { reservationWorkflow, reservations, time } = reservedWorld();
    reservations.byId.mockResolvedValue(expiredReservation());
    const uncorrected = time.now.bind(time);
    const closing = reservationWorkflow.whenClosed(activeReservation());

    vi.spyOn(time, 'now').mockImplementation(() => new Date(uncorrected().getTime() + 300_000));

    expect(await after(time, TEN_MINUTES - 300_000, closing)).toEqual({ kind: 'expired' });
  });

  it('checkNow asks at once and, if nothing has changed, goes back to waiting for the time', async () => {
    const { reservationWorkflow, reservations, time } = reservedWorld();
    void reservationWorkflow.whenClosed(activeReservation(), { checkNow: true });

    await time.advance(TEN_MINUTES - 1);

    expect(reservations.byId).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['cancelled by the person elsewhere', cancelledReservation(), { kind: 'cancelled', bySystem: false }],
    [
      'cancelled by the system',
      cancelledReservation({ cancellationReason: 'SYSTEM_COMPENSATION: ride-9' }),
      { kind: 'cancelled', bySystem: true },
    ],
  ])('tells that it was %s, and it is no longer the active trip', async (_name, closed, closure) => {
    const { reservationWorkflow, reservations, trips } = reservedWorld();
    reservations.byId.mockResolvedValue(closed);

    expect(await reservationWorkflow.whenClosed(activeReservation(), { checkNow: true })).toEqual(closure);
    expect(trips.known()).toEqual({ kind: 'none' });
  });

  it.each([
    ['the reservation cannot be read', ({ reservations }: World) => reservations.byId.mockRejectedValueOnce(timeout())],
    ['its ride cannot be read', ({ rides }: World) => rides.byId.mockRejectedValueOnce(timeout())],
  ])('with time left, if %s, asks again soon instead of waiting for the time to be up', async (_name, fail) => {
    const world = reservedWorld();
    world.reservations.byId.mockResolvedValue(convertedReservation());
    fail(world);

    const closure = await after(world.time, 1000, world.reservationWorkflow.whenClosed(activeReservation(), { checkNow: true }));

    expect(closure).toEqual({ kind: 'moved', trip: { kind: 'riding', ride: activeRide() } });
  });

  it('a check without an answer is not told as active', async () => {
    const { reservationWorkflow, reservations, time } = reservedWorld();
    const onActive = vi.fn();
    reservations.byId.mockRejectedValue(timeout());

    void reservationWorkflow.whenClosed(activeReservation(), { checkNow: true, onActive });
    await time.advance(5000);

    expect(reservations.byId.mock.calls.length).toBeGreaterThan(1);
    expect(onActive).not.toHaveBeenCalled();
  });

  it('after knowing that it is active, starts again with the short pauses', async () => {
    const { reservationWorkflow, reservations, time } = reservedWorld();
    for (let failures = 0; failures < 4; failures++) {
      reservations.byId.mockRejectedValueOnce(timeout());
    }
    void reservationWorkflow.whenClosed(activeReservation(), { checkNow: true });
    await time.advance(TEN_MINUTES);
    const asked = reservations.byId.mock.calls.length;

    await time.advance(1000);

    expect(reservations.byId).toHaveBeenCalledTimes(asked + 1);
  });

  it('with time left, if it cannot tell whether a cancelled one left a ride, asks again soon', async () => {
    const { reservationWorkflow, reservations, rides, time } = reservedWorld();
    reservations.byId.mockResolvedValue(cancelledReservation());
    rides.list.mockRejectedValueOnce(timeout());

    const closure = await after(time, 1000, reservationWorkflow.whenClosed(activeReservation(), { checkNow: true }));

    expect(closure).toEqual({ kind: 'cancelled', bySystem: false });
  });

  it('converted leads to its ride, read by id because the list may not show it yet', async () => {
    const { reservationWorkflow, reservations, rides, trips } = reservedWorld();
    reservations.byId.mockResolvedValue(convertedReservation());
    const trip = { kind: 'riding', ride: activeRide() };

    expect(await reservationWorkflow.whenClosed(activeReservation(), { checkNow: true })).toEqual({ kind: 'moved', trip });
    expect(rides.byId.mock.calls[0][0]).toBe('ride-0456');
    expect(trips.known()).toEqual(trip);
  });

  it('converted into a ride that has already finished leads to its detail', async () => {
    const { reservationWorkflow, reservations, rides, trips } = reservedWorld();
    reservations.byId.mockResolvedValue(convertedReservation());
    rides.byId.mockResolvedValue(finishedRide());

    expect(await reservationWorkflow.whenClosed(activeReservation(), { checkNow: true })).toEqual({
      kind: 'ride-finished',
      rideId: 'ride-0456',
    });
    expect(trips.known()).toEqual({ kind: 'none' });
  });

  it('cancelled by the system because of a ride with another vehicle leads to that ride', async () => {
    const { reservationWorkflow, reservations, rides } = reservedWorld();
    const ride = activeRide({ vehicleId: 'veh-9' });
    reservations.byId.mockResolvedValue(cancelledReservation({ cancellationReason: 'SYSTEM_COMPENSATION: ride-0456' }));
    rides.list.mockResolvedValue(page([ride]));
    rides.byId.mockResolvedValue(ride);

    expect(await reservationWorkflow.whenClosed(activeReservation(), { checkNow: true })).toEqual({
      kind: 'moved',
      trip: { kind: 'riding', ride },
    });
  });

  it('an error that will not go away by insisting is reported', async () => {
    const { reservationWorkflow, reservations } = reservedWorld();
    const error = failure(403, 'forbidden');
    reservations.byId.mockRejectedValue(error);

    await expect(reservationWorkflow.whenClosed(activeReservation(), { checkNow: true })).rejects.toBe(error);
  });

  it('leaving while it asks cancels the request', async () => {
    const { reservationWorkflow, reservations } = reservedWorld();
    reservations.byId.mockImplementation(untilAborted);

    const leaving = leaveDuring((signal) => reservationWorkflow.whenClosed(activeReservation(), { signal, checkNow: true }));

    await expect(leaving).rejects.toThrow(CancelledError);
  });

  it('leaving stops it', async () => {
    const { reservationWorkflow, time } = reservedWorld();
    const screen = new AbortController();
    const following = reservationWorkflow.whenClosed(activeReservation(), { signal: screen.signal });

    screen.abort();

    await expect(following).rejects.toThrow(CancelledError);
    expect(time.pendingTasks()).toBe(0);
  });
});

describe('cancelling', () => {
  const cancel = ({ reservationWorkflow }: World, reason?: string) =>
    reservationWorkflow.cancel(activeReservation(), reason);

  it.each([['He cambiado de planes'], [undefined]])('cancels it with the reason %s', async (reason) => {
    const world = reservedWorld();
    world.reservations.cancel.mockResolvedValue(cancelledReservation());

    expect(await cancel(world, reason)).toEqual({ kind: 'cancelled', bySystem: false });
    expect(world.reservations.cancel.mock.calls[0][0]).toEqual({ reservationId: 'res-0123', reason });
    expect(world.trips.known()).toEqual({ kind: 'none' });
  });

  it('if it was no longer active, tells what became of it', async () => {
    const world = reservedWorld();
    world.reservations.cancel.mockRejectedValue(failure(409, 'invalid-state-transition', { currentState: 'CONVERTED' }));
    world.reservations.byId.mockResolvedValue(convertedReservation());

    expect(await cancel(world)).toEqual({ kind: 'moved', trip: { kind: 'riding', ride: activeRide() } });
  });

  it('if the answer is lost but it was cancelled, it is not an error', async () => {
    const world = reservedWorld();
    world.reservations.cancel.mockRejectedValue(timeout());
    world.reservations.byId.mockResolvedValue(cancelledReservation());

    expect(await cancel(world)).toEqual({ kind: 'cancelled', bySystem: false });
  });

  it('if it is still active, the error of the service is reported and the reservation stays', async () => {
    const world = reservedWorld();
    const error = failure(409, 'concurrent-update');
    world.reservations.cancel.mockRejectedValue(error);

    await expect(cancel(world)).rejects.toBe(error);
    expect(world.trips.known().kind).toBe('reserved');
  });

  it('no longer active but impossible to check is said as it is', async () => {
    const world = reservedWorld();
    world.reservations.cancel.mockRejectedValue(failure(409, 'invalid-state-transition'));
    world.reservations.byId.mockRejectedValue(timeout());

    await expect(cancel(world)).rejects.toThrow('No se ha podido comprobar cómo está la reserva. Inténtalo de nuevo.');
  });
});
