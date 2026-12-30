/** Idempotency-Key: se reutiliza al repetir lo mismo tras un fallo dudoso y un doble clic no envía dos veces. */
import { describe, expect, it } from 'vitest';
import { ApiError, CancelledError } from '../../src/application/apiError';
import { IdempotentActions } from '../../src/application/idempotentActions';
import { sequence } from '../doubles';

const lostAnswer = () => ApiError.network('corr-1', 'timeout');
const rejected = () => new ApiError({ status: 409, problem: { kind: 'vehicle-not-available' }, correlationId: 'corr-2' });

/** Servicio falso que apunta las claves recibidas y responde o falla en orden. */
function service(...results: unknown[]) {
  const keys: string[] = [];
  const call = async (key: string) => {
    keys.push(key);
    const result = results.shift();
    if (result instanceof Error) {
      throw result;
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
    const { keys, call } = service(failure, 'done');

    await expect(actions.run(reserve('veh-1'), call)).rejects.toBe(failure);
    await expect(actions.run(reserve('veh-1'), call)).resolves.toBe('done');

    expect(keys).toEqual(['key-1', 'key-1']);
  });

  it('a success or a definitive error ends the operation, so the next one gets a new key', async () => {
    const actions = new IdempotentActions(sequence());
    const { keys, call } = service('done', rejected(), new Error('invalid data'), 'done');

    await actions.run(reserve('veh-1'), call);
    await expect(actions.run(reserve('veh-1'), call)).rejects.toThrow(ApiError);
    await expect(actions.run(reserve('veh-1'), call)).rejects.toThrow('invalid data');
    await actions.run(reserve('veh-1'), call);

    expect(keys).toEqual(['key-1', 'key-2', 'key-3', 'key-4']);
  });

  it('different data or a different operation gets a different key', async () => {
    const actions = new IdempotentActions(sequence());
    const { keys, call } = service(lostAnswer(), 'done', 'done', 'done');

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

  it('a password is not kept in memory while its registration is pending', async () => {
    const actions = new IdempotentActions(sequence());
    const { keys, call } = service(lostAnswer(), lostAnswer(), 'done');
    const register = (password: string) => ({ name: 'register', data: { email: 'laura@example.com', password } });

    await expect(actions.run(register('secret-one'), call)).rejects.toThrow();
    await expect(actions.run(register('secret-two'), call)).rejects.toThrow();
    const kept = [...(Reflect.get(actions, 'pending') as Map<string, string>).entries()].flat().join();
    await actions.run(register('secret-one'), call);

    expect(kept).toContain('register#');
    expect(kept).not.toContain('secret');
    expect(kept).not.toContain('laura');
    expect(keys).toEqual(['key-1', 'key-2', 'key-1']);
  });

  it('forgets every key when the session closes, even with an operation in progress', async () => {
    const actions = new IdempotentActions(sequence());
    const { keys, call } = service(lostAnswer(), lostAnswer(), 'done');

    await expect(actions.run(reserve('veh-1'), call)).rejects.toThrow();
    actions.forgetAll();
    const inProgress = actions.run(reserve('veh-1'), call);
    actions.forgetAll();
    await expect(inProgress).rejects.toThrow();
    await actions.run(reserve('veh-1'), call);

    expect(keys).toEqual(['key-1', 'key-2', 'key-3']);
  });
});
