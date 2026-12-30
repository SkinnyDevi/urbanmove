/** Buscar el perfil propio: la espera tras el alta, cuándo se deja y qué no es un perfil que falta. */
import { describe, expect, it } from 'vitest';
import { ApiError, CancelledError } from '../../src/application/apiError';
import type { Problem } from '../../src/application/problem';
import { ProfileFinder } from '../../src/application/profileFinder';
import type { Profile } from '../../src/domain/profile';
import { ManualTime, settle } from '../doubles';
import { profile } from '../fixtures';

const failure = (status: number, kind: Exclude<Problem['kind'], 'validation'>) =>
  new ApiError({ status, problem: { kind }, correlationId: 'c' });
const notYet = () => failure(404, 'not-found');

/** Contesta por orden; la última lectura se repite. */
function setUp({ reads = [profile()] }: { reads?: Array<Profile | Error> } = {}) {
  const time = new ManualTime();
  let readCount = 0;
  const mine = async () => {
    readCount++;
    const next = reads.length > 1 ? reads.shift()! : reads[0];
    if (next instanceof Error) {
      throw next;
    }
    return next;
  };
  return { finder: new ProfileFinder({ profiles: { mine }, scheduler: time }), time, reads: () => readCount };
}

describe('finding the profile', () => {
  it('does not wait if it is there', async () => {
    const { finder, time } = setUp();
    let preparing = 0;

    expect(await finder.find({ onPreparing: () => preparing++ })).toEqual({ kind: 'found', profile: profile() });
    expect([preparing, time.pendingTasks()]).toEqual([0, 0]);
  });

  it('waits for a profile that has just been created, saying so once', async () => {
    const { finder, time, reads } = setUp({ reads: [notYet(), notYet(), profile()] });
    let preparing = 0;
    const loading = finder.find({ onPreparing: () => preparing++ });

    await settle();
    expect([preparing, reads()]).toEqual([1, 1]);
    await time.advance(3000);

    expect(await loading).toEqual({ kind: 'found', profile: profile() });
    expect([preparing, reads(), time.pendingTasks()]).toEqual([1, 3, 0]);
  });

  it('gives up after a while', async () => {
    const { finder, time, reads } = setUp({ reads: [notYet()] });
    const loading = finder.find();

    await time.advance(15_000);

    expect(await loading).toEqual({ kind: 'missing' });
    expect([reads(), time.pendingTasks()]).toEqual([6, 0]);
  });

  it('any other error is not a missing profile', async () => {
    const { finder, reads } = setUp({ reads: [failure(503, 'dependency-unavailable')] });

    await expect(finder.find()).rejects.toMatchObject({ status: 503 });
    expect(reads()).toBe(1);
  });

  it('leaving the screen stops the wait', async () => {
    const { finder, time, reads } = setUp({ reads: [notYet()] });
    const leaving = new AbortController();
    const loading = finder.find({ signal: leaving.signal });
    const outcome = expect(loading).rejects.toThrow(CancelledError);
    await settle();

    leaving.abort();
    await outcome;
    await time.advance(60_000);

    expect([reads(), time.pendingTasks()]).toEqual([1, 0]);
  });
});
