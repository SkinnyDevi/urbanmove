/** Trayecto activo con servicios falsos que se comportan como los reales: listados con retraso y lecturas por id al día. */
import { describe, expect, it } from 'vitest';
import { ActiveTrip, vehicleOf, type CurrentTrip } from '../../src/application/activeTrip';
import { ApiError, CancelledError, UserFacingError } from '../../src/application/apiError';
import { IdempotentActions } from '../../src/application/idempotentActions';
import type { RequestOptions } from '../../src/application/ports/devicePorts';
import type { TripQuery } from '../../src/application/ports/tripPorts';
import type { Page } from '../../src/domain/fleet';
import type { Reservation } from '../../src/domain/reservation';
import type { Ride } from '../../src/domain/ride';
import { ManualTime, sequence, settle } from '../doubles';
import {
  activeReservation,
  activeRide,
  cancelledReservation,
  convertedReservation,
  finishedRide,
  page,
  USER_ID,
} from '../fixtures';

/** `pages` es lo que dice el listado (la última se repite) y `items` lo que hay de verdad al leer por id. */
function resource<T>(pages: Page<T>[], items: Record<string, T>) {
  const queries: Array<TripQuery<string>> = [];
  const read: string[] = [];
  return {
    queries,
    read,
    list: async (query: TripQuery<string>) => {
      queries.push(query);
      return pages.length > 1 ? pages.shift()! : pages[0];
    },
    byId: async (id: string) => {
      read.push(id);
      const item = items[id];
      if (item === undefined) {
        throw new ApiError({ status: 404, problem: { kind: 'not-found' }, correlationId: 'c' });
      }
      return item;
    },
  };
}

type Resource<T> = ReturnType<typeof resource<T>>;

function setUp(options: { rides?: Resource<Ride>; reservations?: Resource<Reservation> } = {}) {
  const time = new ManualTime();
  const rides = options.rides ?? resource<Ride>([page<Ride>([])], {});
  const reservations = options.reservations ?? resource<Reservation>([page<Reservation>([])], {});
  const cancellations: Array<{ id: string; reason?: string; key: string }> = [];
  const answers: Array<Reservation | Error> = [];
  const trip = new ActiveTrip({
    rides,
    reservations: {
      ...reservations,
      cancel: async ({ reservationId: id, reason }, key) => {
        cancellations.push({ id, reason, key });
        const answer = answers.shift();
        if (answer instanceof Error) {
          throw answer;
        }
        return answer!;
      },
    },
    actions: new IdempotentActions(sequence()),
    scheduler: time,
  });
  return { trip, time, rides, reservations, cancellations, answers };
}

const RIDE = activeRide();
const RESERVATION = activeReservation();

describe('finding the active trip', () => {
  it('looks for the ride before the reservation, which stays ACTIVE for a while after starting', async () => {
    const { trip, reservations } = setUp({
      rides: resource<Ride>([page<Ride>([RIDE])], { [RIDE.rideId]: RIDE }),
      reservations: resource<Reservation>([page<Reservation>([RESERVATION])], { [RESERVATION.reservationId]: RESERVATION }),
    });

    await expect(trip.current(USER_ID)).resolves.toEqual({ kind: 'riding', ride: RIDE });
    expect(reservations.queries).toEqual([]);
  });

  it('finds the reservation when there is no ride, and nothing when there is neither', async () => {
    const reserved = setUp({
      reservations: resource<Reservation>([page<Reservation>([RESERVATION])], { [RESERVATION.reservationId]: RESERVATION }),
    });

    await expect(reserved.trip.current(USER_ID)).resolves.toEqual({ kind: 'reserved', reservation: RESERVATION });
    await expect(setUp().trip.current(USER_ID)).resolves.toEqual({ kind: 'none' });
  });

  describe('when the reservation has become a ride that the list does not show yet', () => {
    const converted = convertedReservation({ reservationId: RESERVATION.reservationId, rideId: RIDE.rideId });
    const services = (ride: Ride, listed: Reservation[]) => ({
      rides: resource<Ride>([page<Ride>([])], { [RIDE.rideId]: ride }),
      reservations: resource<Reservation>([page(listed)], { [RESERVATION.reservationId]: converted }),
    });

    it('follows it to the ride if the reservation was known', async () => {
      const { trip } = setUp(services(RIDE, []));
      trip.record({ kind: 'reserved', reservation: RESERVATION });

      await expect(trip.current(USER_ID)).resolves.toEqual({ kind: 'riding', ride: RIDE });
    });

    it('follows it also if a list with old data still shows it as active', async () => {
      const { trip } = setUp(services(RIDE, [RESERVATION]));

      await expect(trip.current(USER_ID)).resolves.toEqual({ kind: 'riding', ride: RIDE });
    });

    it('there is none if that ride has already finished', async () => {
      const { trip } = setUp(services(finishedRide({ rideId: RIDE.rideId }), [RESERVATION]));

      await expect(trip.current(USER_ID)).resolves.toEqual({ kind: 'none' });
    });
  });

  it('a reservation already used is not active again if its ride ends before the service finds out', async () => {
    const ride = activeRide({ reservationId: RESERVATION.reservationId });
    const { trip } = setUp({
      reservations: resource<Reservation>([page<Reservation>([RESERVATION])], { [RESERVATION.reservationId]: RESERVATION }),
    });
    trip.record({ kind: 'riding', ride });
    trip.record({ kind: 'none' });

    await expect(trip.current(USER_ID)).resolves.toEqual({ kind: 'none' });
  });

  it('follows the reservation that became a ride although another one is checked after it', async () => {
    const [used, cancelled] = [RESERVATION, activeReservation({ reservationId: 'res-other' })];
    const { trip } = setUp({
      rides: resource<Ride>([page<Ride>([])], { [RIDE.rideId]: RIDE }),
      reservations: resource<Reservation>([page<Reservation>([used, cancelled])], {
        [used.reservationId]: convertedReservation({ reservationId: used.reservationId, rideId: RIDE.rideId }),
        [cancelled.reservationId]: cancelledReservation({ reservationId: cancelled.reservationId }),
      }),
    });

    await expect(trip.current(USER_ID)).resolves.toEqual({ kind: 'riding', ride: RIDE });
  });

  it('asks only for what is active and belongs to the user', async () => {
    const { trip, rides, reservations } = setUp();

    await trip.current(USER_ID);

    expect(rides.queries).toEqual([{ userId: USER_ID, statuses: ['ACTIVE'], cursor: undefined }]);
    expect(reservations.queries).toEqual([{ userId: USER_ID, statuses: ['ACTIVE'], cursor: undefined }]);
  });

  it('does not trust a list that still shows as ACTIVE a ride already finished', async () => {
    const { trip, rides } = setUp({ rides: resource<Ride>([page<Ride>([RIDE])], { [RIDE.rideId]: finishedRide() }) });

    await expect(trip.findRide(USER_ID)).resolves.toBeNull();
    expect(rides.read).toEqual([RIDE.rideId]);
  });

  it('follows the cursor through empty and partial pages', async () => {
    const stale = activeReservation({ reservationId: 'res-old' });
    const { trip, reservations } = setUp({
      reservations: resource<Reservation>(
        [page<Reservation>([], 'c1'), page<Reservation>([stale], 'c2'), page<Reservation>([RESERVATION])],
        { 'res-old': cancelledReservation({ reservationId: 'res-old' }), [RESERVATION.reservationId]: RESERVATION },
      ),
    });

    await expect(trip.findReservation(USER_ID)).resolves.toEqual(RESERVATION);
    expect(reservations.queries.map((query) => query.cursor)).toEqual([undefined, 'c1', 'c2']);
  });

  it('gives up with an error, and not with "there is none", when the list never ends', async () => {
    const { trip, reservations } = setUp({ reservations: resource<Reservation>([page<Reservation>([], 'again')], {}) });

    await expect(trip.findReservation(USER_ID)).rejects.toThrow(UserFacingError);
    expect(reservations.queries).toHaveLength(20);
  });

  it('checks by id the ride a 409 mentions, without waiting for the list to show it', async () => {
    const { trip, rides } = setUp({ rides: resource<Ride>([page<Ride>([])], { [RIDE.rideId]: RIDE }) });

    await expect(trip.findRide(USER_ID, { knownId: RIDE.rideId })).resolves.toEqual(RIDE);
    expect(rides.queries).toEqual([]);
  });
});

describe('a candidate that cannot be read', () => {
  const failing = (status: number, kind: 'not-found' | 'forbidden' | 'dependency-unavailable') =>
    new ApiError({ status, problem: { kind }, correlationId: 'c' });

  /** El viaje bueno solo aparece en el listado; leer cualquier otro da el error indicado. */
  function ridesWhereOthersFail(error: Error) {
    const rides = resource<Ride>([page<Ride>([activeRide({ rideId: 'ride-other' }), RIDE])], {});
    return { ...rides, byId: async (id: string) => (id === RIDE.rideId ? RIDE : Promise.reject(error)) };
  }

  it.each([failing(404, 'not-found'), failing(403, 'forbidden')])('is not the one, and the search goes on ($status)', async (error) => {
    const { trip } = setUp({ rides: ridesWhereOthersFail(error) });

    await expect(trip.findRide(USER_ID, { knownId: 'ride-gone' })).resolves.toEqual(RIDE);
  });

  it('for any other reason leaves the search in doubt', async () => {
    const { trip } = setUp({ rides: ridesWhereOthersFail(failing(503, 'dependency-unavailable')) });

    await expect(trip.findRide(USER_ID, { knownId: 'ride-gone' })).rejects.toMatchObject({ status: 503 });
  });

  it('a recorded ride that no longer exists does not block the search for ever', async () => {
    const { trip } = setUp();
    trip.record({ kind: 'riding', ride: RIDE });

    await expect(trip.current(USER_ID)).resolves.toEqual({ kind: 'none' });
  });
});

describe('waiting for the list to catch up', () => {
  it('searches again after growing pauses until it appears', async () => {
    const { trip, time, rides } = setUp({
      rides: resource<Ride>([page<Ride>([]), page<Ride>([]), page<Ride>([RIDE])], { [RIDE.rideId]: RIDE }),
    });

    const found = trip.awaitRide(USER_ID);
    await time.advance(1499);
    expect(rides.queries).toHaveLength(2);
    await time.advance(1);

    await expect(found).resolves.toEqual(RIDE);
    expect(time.pendingTasks()).toBe(0);
  });

  it('is bounded, and answers null if it never appears', async () => {
    const { trip, time, reservations } = setUp();

    const found = trip.awaitReservation(USER_ID);
    await time.advance(60_000);

    await expect(found).resolves.toBeNull();
    expect(reservations.queries).toHaveLength(4);
  });

  it('stops when the user leaves the screen', async () => {
    const { trip, time, rides } = setUp();
    const leaving = new AbortController();

    const found = trip.awaitRide(USER_ID, { signal: leaving.signal });
    const cancelled = expect(found).rejects.toThrow(CancelledError);
    await time.advance(100);
    leaving.abort();

    await cancelled;
    await time.advance(60_000);
    expect(rides.queries).toHaveLength(1);
  });
});

describe('what is known about the trip', () => {
  it('is announced each time it is recorded or looked up', async () => {
    const { trip } = setUp();
    const announced: CurrentTrip[] = [];
    const unsubscribe = trip.subscribe((current) => announced.push(current));

    trip.record({ kind: 'riding', ride: RIDE });
    trip.record({ kind: 'none' });
    await trip.current(USER_ID);
    unsubscribe();
    trip.record({ kind: 'reserved', reservation: RESERVATION });

    expect(announced).toEqual([{ kind: 'riding', ride: RIDE }, { kind: 'none' }, { kind: 'none' }]);
    expect(trip.known()).toEqual({ kind: 'reserved', reservation: RESERVATION });
  });

  it('a ride just started is found although the list does not show it yet', async () => {
    const { trip } = setUp({ rides: resource<Ride>([page<Ride>([])], { [RIDE.rideId]: RIDE }) });

    trip.record({ kind: 'riding', ride: RIDE });

    await expect(trip.current(USER_ID)).resolves.toEqual({ kind: 'riding', ride: RIDE });
  });

  it('a recorded ride that has already finished is looked up again in the list', async () => {
    const { trip } = setUp({ rides: resource<Ride>([page<Ride>([RIDE])], { [RIDE.rideId]: finishedRide() }) });

    trip.record({ kind: 'riding', ride: RIDE });

    await expect(trip.current(USER_ID)).resolves.toEqual({ kind: 'none' });
  });

  it('a slow search does not overwrite what was recorded meanwhile', async () => {
    const { trip } = setUp();

    const slow = trip.current(USER_ID);
    trip.record({ kind: 'riding', ride: RIDE });

    await expect(slow).resolves.toEqual({ kind: 'riding', ride: RIDE });
    expect(trip.known()).toEqual({ kind: 'riding', ride: RIDE });
  });
});

describe('searches that overlap', () => {
  /** Dos búsquedas empezadas en orden; cada una termina cuando se le dice, con lo que se le diga. */
  async function overlapping() {
    const answers: Array<(ride: Ride) => void> = [];
    const rides = { ...resource<Ride>([page<Ride>([])], {}), byId: () => new Promise<Ride>((resolve) => answers.push(resolve)) };
    const { trip } = setUp({ rides });
    trip.record({ kind: 'riding', ride: RIDE });
    const older = trip.current(USER_ID);
    const newer = trip.current(USER_ID);
    await settle();
    return { trip, older, newer, answerOlder: answers[0], answerNewer: answers[1] };
  }

  it('the older one ends first and does not invalidate the newer one', async () => {
    const { trip, older, newer, answerOlder, answerNewer } = await overlapping();

    answerOlder(RIDE);
    await expect(older).resolves.toEqual({ kind: 'riding', ride: RIDE });
    answerNewer(finishedRide());

    await expect(newer).resolves.toEqual({ kind: 'none' });
    expect(trip.known()).toEqual({ kind: 'none' });
  });

  it('the older one ends last and does not overwrite the newer one', async () => {
    const { trip, older, newer, answerOlder, answerNewer } = await overlapping();

    answerNewer(finishedRide());
    await expect(newer).resolves.toEqual({ kind: 'none' });
    answerOlder(RIDE);

    await expect(older).resolves.toEqual({ kind: 'none' });
    expect(trip.known()).toEqual({ kind: 'none' });
  });

  it('what is recorded meanwhile is newer than both', async () => {
    const { trip, older, newer, answerOlder, answerNewer } = await overlapping();
    const reserved: CurrentTrip = { kind: 'reserved', reservation: RESERVATION };

    trip.record(reserved);
    answerOlder(RIDE);
    answerNewer(finishedRide());

    await expect(Promise.all([older, newer])).resolves.toEqual([reserved, reserved]);
    expect(trip.known()).toEqual(reserved);
  });
});

describe('leaving the screen', () => {
  it('cancels every request of a search and of a cancellation', async () => {
    const { signal } = new AbortController();
    const signals: Array<AbortSignal | undefined> = [];
    const listing = async (_query: unknown, options?: RequestOptions) => (signals.push(options?.signal), page([RIDE]));
    const trip = new ActiveTrip({
      rides: { list: listing, byId: async (_id, options) => (signals.push(options?.signal), finishedRide()) },
      reservations: {
        list: async (_query, options) => (signals.push(options?.signal), page([RESERVATION])),
        byId: async (_id, options) => (signals.push(options?.signal), RESERVATION),
        cancel: async (_cancellation, _key, options) => (signals.push(options?.signal), cancelledReservation()),
      },
      actions: new IdempotentActions(sequence()),
      scheduler: new ManualTime(),
    });

    await trip.current(USER_ID, { signal });
    await trip.cancel('res-0123', undefined, { signal });

    expect(signals).toEqual([signal, signal, signal, signal, signal]);
  });
});

describe('cancelling the reservation', () => {
  it('two reservations cancelled for the same reason are two operations', async () => {
    const { trip, cancellations, answers } = setUp();
    answers.push(ApiError.network('c', 'timeout'), cancelledReservation({ reservationId: 'res-2' }));

    await expect(trip.cancel('res-1')).rejects.toThrow(ApiError);
    await trip.cancel('res-2');

    expect(cancellations).toMatchObject([{ id: 'res-1', key: 'key-1' }, { id: 'res-2', key: 'key-2' }]);
  });

  it('forgets only the reservation that was cancelled', async () => {
    const { trip, answers } = setUp();
    trip.record({ kind: 'reserved', reservation: RESERVATION });
    answers.push(cancelledReservation({ reservationId: 'res-old' }));

    await trip.cancel('res-old');

    expect(trip.known()).toEqual({ kind: 'reserved', reservation: RESERVATION });
  });


  it('sends the reason with an Idempotency-Key and forgets the reservation', async () => {
    const { trip, cancellations, answers } = setUp();
    trip.record({ kind: 'reserved', reservation: RESERVATION });
    answers.push(cancelledReservation());

    await expect(trip.cancel('res-0123', 'He cambiado de planes')).resolves.toEqual({
      kind: 'cancelled',
      reservation: cancelledReservation(),
    });
    expect(cancellations).toEqual([{ id: 'res-0123', reason: 'He cambiado de planes', key: 'key-1' }]);
    expect(trip.known()).toEqual({ kind: 'none' });
  });

  it('repeating it after a network failure uses the same key', async () => {
    const { trip, cancellations, answers } = setUp();
    answers.push(ApiError.network('c', 'timeout'), cancelledReservation());

    await expect(trip.cancel('res-0123')).rejects.toThrow(ApiError);
    await trip.cancel('res-0123');

    expect(cancellations.map(({ key }) => key)).toEqual(['key-1', 'key-1']);
  });

  it('a reservation that was no longer active is a result, not an error', async () => {
    const { trip, answers } = setUp();
    const { status: currentState } = convertedReservation();
    answers.push(
      new ApiError({ status: 409, problem: { kind: 'invalid-state-transition', currentState, action: 'CANCEL' }, correlationId: 'c' }),
    );

    await expect(trip.cancel('res-0123')).resolves.toEqual({ kind: 'no-longer-active', currentState: 'CONVERTED' });
  });

  it('any other conflict is still an error', async () => {
    const { trip, answers } = setUp();
    answers.push(new ApiError({ status: 409, problem: { kind: 'concurrent-update' }, correlationId: 'c' }));

    await expect(trip.cancel('res-0123')).rejects.toMatchObject({ problem: { kind: 'concurrent-update' } });
  });

  it('an invalid reason is not sent', async () => {
    const { trip, cancellations } = setUp();

    await expect(trip.cancel('res-0123', 'SYSTEM_COMPENSATION: x')).rejects.toThrow(UserFacingError);
    expect(cancellations).toEqual([]);
  });
});

describe('the vehicle of the trip', () => {
  it('is the one being ridden or reserved, if any', () => {
    const ride = activeRide({ vehicleId: 'veh-1' });
    const reservation = activeReservation({ vehicleId: 'veh-2' });

    expect(vehicleOf({ kind: 'riding', ride })).toBe('veh-1');
    expect(vehicleOf({ kind: 'reserved', reservation })).toBe('veh-2');
    expect(vehicleOf({ kind: 'none' })).toBeNull();
  });
});
