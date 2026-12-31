/** Idempotency-Key: se reutiliza al repetir lo mismo tras un fallo dudoso y un doble clic no envía dos veces. */
import { describe, expect, it } from 'vitest';
import { ApiError, CancelledError } from '../../src/application/apiError';
import { IdempotentActions } from '../../src/application/idempotentActions';
import { isActiveReservation, type Reservation } from '../../src/domain/reservation';
import { isActiveRide, type Ride } from '../../src/domain/ride';
import { sequence } from '../doubles';
import { activeReservation, activeRide, cancelledReservation, expiredReservation, finishedRide } from '../fixtures';

const lostAnswer = () => ApiError.network('corr-1', 'timeout');
const rejected = () => new ApiError({ status: 409, problem: { kind: 'vehicle-not-available' }, correlationId: 'corr-2' });

/** Servicio falso que apunta las claves recibidas y responde o falla en orden. */
function service<T>(...results: Array<T | Error>) {
  const keys: string[] = [];
  const call = async (key: string) => {
    keys.push(key);
    const result = results.shift();
    if (result === undefined || result instanceof Error) {
      throw result ?? new Error('Unexpected call');
    }
    return result;
  };
  return { keys, call };
}

const reserve = (vehicleId: string) => ({ name: 'create-reservation', data: { vehicleId } });

describe('idempotent actions', () => {
  it.each([
    ['a network failure', lostAnswer()],
    ['a 503', new ApiError({ status: 503, problem: { kind: 'dependency-unavailable' }, correlationId: 'c' })],
    ['leaving the screen halfway', new CancelledError()],
  ])('repeating the same operation after %s reuses the key', async (_name, failure) => {
    const actions = new IdempotentActions(sequence());
    const { keys, call } = service<string>(failure, 'done');

    await expect(actions.run(reserve('veh-1'), call)).rejects.toBe(failure);
    await expect(actions.run(reserve('veh-1'), call)).resolves.toBe('done');

    expect(keys).toEqual(['key-1', 'key-1']);
  });

  it('a success or a definitive error ends the operation, so the next one gets a new key', async () => {
    const actions = new IdempotentActions(sequence());
    const { keys, call } = service<string>('done', rejected(), new Error('invalid data'), 'done');

    await actions.run(reserve('veh-1'), call);
    await expect(actions.run(reserve('veh-1'), call)).rejects.toThrow(ApiError);
    await expect(actions.run(reserve('veh-1'), call)).rejects.toThrow('invalid data');
    await actions.run(reserve('veh-1'), call);

    expect(keys).toEqual(['key-1', 'key-2', 'key-3', 'key-4']);
  });

  it('different data or a different operation gets a different key', async () => {
    const actions = new IdempotentActions(sequence());
    const { keys, call } = service<string>(lostAnswer(), 'done', 'done', 'done');

    await expect(actions.run(reserve('veh-1'), call)).rejects.toThrow();
    await actions.run(reserve('veh-2'), call);
    await actions.run({ name: 'start-ride', data: { vehicleId: 'veh-1' } }, call);
    await actions.run(reserve('veh-1'), call);

    expect(keys).toEqual(['key-1', 'key-2', 'key-3', 'key-1']);
  });

  it('a double click shares the promise in progress and sends a single request', async () => {
    const actions = new IdempotentActions(sequence());
    const keys: string[] = [];
    let answer: (value: string) => void = () => undefined;
    const call = (key: string) => {
      keys.push(key);
      return new Promise<string>((resolve) => (answer = resolve));
    };

    const first = actions.run(reserve('veh-1'), call);
    const second = actions.run(reserve('veh-1'), call);
    answer('done');

    await expect(Promise.all([first, second])).resolves.toEqual(['done', 'done']);
    expect(keys).toEqual(['key-1']);
    void actions.run(reserve('veh-1'), call);
    expect(keys).toEqual(['key-1', 'key-2']);
  });

  it('the data can include a password: a different one is another operation', async () => {
    const actions = new IdempotentActions(sequence());
    const { keys, call } = service<string>(lostAnswer(), lostAnswer(), 'done');
    const register = (password: string) => ({ name: 'register', data: { email: 'laura@example.com', password } });

    await expect(actions.run(register('secret-one'), call)).rejects.toThrow();
    await expect(actions.run(register('secret-two'), call)).rejects.toThrow();
    await actions.run(register('secret-one'), call);

    expect(keys).toEqual(['key-1', 'key-2', 'key-1']);
  });
});

describe('a reused key whose result is no longer valid', () => {
  const reservation = reserve('veh-1');
  const ride = { name: 'start-ride', data: { vehicleId: 'veh-1' } };

  it('reserving again after cancelling the reservation nobody saw gives a new one', async () => {
    const actions = new IdempotentActions(sequence());
    const { keys, call } = service<Reservation>(lostAnswer(), cancelledReservation(), activeReservation({ reservationId: 'res-new' }));

    await expect(actions.run(reservation, call, isActiveReservation)).rejects.toThrow(ApiError);
    const again = await actions.run(reservation, call, isActiveReservation);

    expect(again).toMatchObject({ reservationId: 'res-new', status: 'ACTIVE' });
    expect(keys).toEqual(['key-1', 'key-1', 'key-2']);
  });

  it('starting again after finishing the ride nobody saw gives a new one', async () => {
    const actions = new IdempotentActions(sequence());
    const { keys, call } = service<Ride>(lostAnswer(), finishedRide(), activeRide({ rideId: 'ride-new' }));

    await expect(actions.run(ride, call, isActiveRide)).rejects.toThrow(ApiError);

    await expect(actions.run(ride, call, isActiveRide)).resolves.toMatchObject({ rideId: 'ride-new', status: 'ACTIVE' });
    expect(keys).toEqual(['key-1', 'key-1', 'key-2']);
  });

  it('is what was wanted if it is still valid', async () => {
    const actions = new IdempotentActions(sequence());
    const { keys, call } = service<Reservation>(lostAnswer(), activeReservation());

    await expect(actions.run(reservation, call, isActiveReservation)).rejects.toThrow(ApiError);
    await actions.run(reservation, call, isActiveReservation);

    expect(keys).toEqual(['key-1', 'key-1']);
  });

  it('is repeated only once, and never when the key was new', async () => {
    const actions = new IdempotentActions(sequence());
    const { keys, call } = service<Reservation>(expiredReservation(), lostAnswer(), expiredReservation(), expiredReservation());

    await expect(actions.run(reservation, call, isActiveReservation)).resolves.toMatchObject({ status: 'EXPIRED' });
    expect(keys).toEqual(['key-1']);
    await expect(actions.run(reservation, call, isActiveReservation)).rejects.toThrow(ApiError);
    await expect(actions.run(reservation, call, isActiveReservation)).resolves.toMatchObject({ status: 'EXPIRED' });

    expect(keys).toEqual(['key-1', 'key-2', 'key-2', 'key-3']);
  });

  it('keeps the new key if the repetition is also left in doubt', async () => {
    const actions = new IdempotentActions(sequence());
    const { keys, call } = service<Reservation>(lostAnswer(), cancelledReservation(), lostAnswer(), activeReservation());

    await expect(actions.run(reservation, call, isActiveReservation)).rejects.toThrow(ApiError);
    await expect(actions.run(reservation, call, isActiveReservation)).rejects.toThrow(ApiError);
    await actions.run(reservation, call, isActiveReservation);

    expect(keys).toEqual(['key-1', 'key-1', 'key-2', 'key-2']);
  });

  it('is not repeated if the session has closed meanwhile: it would be done in the name of the next person', async () => {
    const actions = new IdempotentActions(sequence());
    const { keys, call } = service<Reservation>(lostAnswer(), cancelledReservation());

    await expect(actions.run(reservation, call, isActiveReservation)).rejects.toThrow(ApiError);
    const inProgress = actions.run(reservation, call, isActiveReservation);
    actions.forgetAll();

    await expect(inProgress).resolves.toMatchObject({ status: 'CANCELLED' });
    expect(keys).toEqual(['key-1', 'key-1']);
  });
});

describe('when the session closes', () => {
  /** Servicio falso que contesta cuando se le dice, para dejar operaciones a medias. */
  function slowService() {
    const answers: Array<{ key: string; succeed: () => void; fail: (error: Error) => void }> = [];
    const call = (key: string) =>
      new Promise<string>((resolve, reject) => answers.push({ key, succeed: () => resolve(`result of ${key}`), fail: reject }));
    return { answers, call };
  }

  it('forgets every key, even with an operation in progress', async () => {
    const actions = new IdempotentActions(sequence());
    const { keys, call } = service<string>(lostAnswer(), lostAnswer(), 'done');

    await expect(actions.run(reserve('veh-1'), call)).rejects.toThrow();
    actions.forgetAll();
    const inProgress = actions.run(reserve('veh-1'), call);
    actions.forgetAll();
    await expect(inProgress).rejects.toThrow();
    await actions.run(reserve('veh-1'), call);

    expect(keys).toEqual(['key-1', 'key-2', 'key-3']);
  });

  it('the next person does not share an operation that was in progress', async () => {
    const actions = new IdempotentActions(sequence());
    const { answers, call } = slowService();

    const previous = actions.run(reserve('veh-1'), call);
    actions.forgetAll();
    const next = actions.run(reserve('veh-1'), call);
    answers.forEach(({ succeed }) => succeed());

    await expect(previous).resolves.toBe('result of key-1');
    await expect(next).resolves.toBe('result of key-2');
  });

  it('the late end of an old operation affects neither the key nor the double click of the new one', async () => {
    const actions = new IdempotentActions(sequence());
    const { answers, call } = slowService();
    const previous = actions.run(reserve('veh-1'), call);
    actions.forgetAll();
    const next = actions.run(reserve('veh-1'), call);

    answers[0].succeed();
    await previous;
    const doubleClick = actions.run(reserve('veh-1'), call);
    expect(answers).toHaveLength(2);
    answers[1].fail(lostAnswer());
    await expect(next).rejects.toThrow(ApiError);
    await expect(doubleClick).rejects.toThrow(ApiError);
    void actions.run(reserve('veh-1'), call);

    expect(answers.map(({ key }) => key)).toEqual(['key-1', 'key-2', 'key-2']);
  });
});
