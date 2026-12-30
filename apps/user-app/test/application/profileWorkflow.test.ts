/** Perfil propio: la espera tras el alta y qué pasa con lo escrito cuando no se puede guardar a la primera. */
import { describe, expect, it } from 'vitest';
import { ApiError, CancelledError } from '../../src/application/apiError';
import type { Problem } from '../../src/application/problem';
import { editable, ProfileWorkflow } from '../../src/application/profileWorkflow';
import type { Profile, ProfileUpdate } from '../../src/domain/profile';
import { ManualTime, settle } from '../doubles';
import { profile } from '../fixtures';

const failure = (status: number, kind: Exclude<Problem['kind'], 'validation'>, extra: { closedSession?: boolean } = {}) =>
  new ApiError({ status, problem: { kind }, correlationId: 'c', ...extra });
const notYet = () => failure(404, 'not-found');

/** Contesta por orden; la última lectura se repite. */
function setUp({ reads = [profile()], updates = [] }: { reads?: Array<Profile | Error>; updates?: Array<Profile | Error> } = {}) {
  const time = new ManualTime();
  const sent: ProfileUpdate[] = [];
  let readCount = 0;
  const answer = (next: Profile | Error | undefined) => {
    if (next === undefined || next instanceof Error) {
      throw next ?? new Error('Unexpected request');
    }
    return next;
  };
  const profiles = {
    mine: async () => (readCount++, answer(reads.length > 1 ? reads.shift() : reads[0])),
    update: async (update: ProfileUpdate) => (sent.push(update), answer(updates.shift())),
  };
  return { workflow: new ProfileWorkflow({ profiles, scheduler: time }), time, sent, reads: () => readCount };
}

describe('loading the profile', () => {
  it('does not wait if it is there', async () => {
    const { workflow, time } = setUp();
    let preparing = 0;

    expect(await workflow.load({ onPreparing: () => preparing++ })).toEqual({ kind: 'found', profile: profile() });
    expect([preparing, time.pendingTasks()]).toEqual([0, 0]);
  });

  it('waits for a profile that has just been created, saying so', async () => {
    const { workflow, time, reads } = setUp({ reads: [notYet(), notYet(), profile()] });
    let preparing = 0;
    const loading = workflow.load({ onPreparing: () => preparing++ });

    await settle();
    expect([preparing, reads()]).toEqual([1, 1]);
    await time.advance(3000);

    expect(await loading).toEqual({ kind: 'found', profile: profile() });
    expect([reads(), time.pendingTasks()]).toEqual([3, 0]);
  });

  it('gives up after a while', async () => {
    const { workflow, time, reads } = setUp({ reads: [notYet()] });
    const loading = workflow.load();

    await time.advance(15_000);

    expect(await loading).toEqual({ kind: 'missing' });
    expect([reads(), time.pendingTasks()]).toEqual([6, 0]);
  });

  it('any other error is not a missing profile', async () => {
    const { workflow, reads } = setUp({ reads: [failure(503, 'dependency-unavailable')] });

    await expect(workflow.load()).rejects.toMatchObject({ status: 503 });
    expect(reads()).toBe(1);
  });

  it('leaving the screen stops the wait', async () => {
    const { workflow, time, reads } = setUp({ reads: [notYet()] });
    const leaving = new AbortController();
    const loading = workflow.load({ signal: leaving.signal });
    const outcome = expect(loading).rejects.toThrow(CancelledError);
    await settle();

    leaving.abort();
    await outcome;
    await time.advance(60_000);

    expect([reads(), time.pendingTasks()]).toEqual([1, 0]);
  });
});

describe('saving the profile', () => {
  const desired = { ...editable(profile()), fullName: 'Laura S.', phone: null };
  const changed = { fullName: 'Laura S.', phone: null };

  it('sends the version and only what changes', async () => {
    const saved = profile({ ...changed, version: 3 });
    const { workflow, sent, reads } = setUp({ updates: [saved] });

    expect(await workflow.save(profile(), desired)).toEqual({ kind: 'saved', profile: saved });
    expect(sent).toEqual([{ ...changed, version: 2 }]);
    expect(reads()).toBe(0);
  });

  it('sends nothing if nothing changes', async () => {
    const { workflow, sent } = setUp();

    expect(await workflow.save(profile(), editable(profile()))).toEqual({ kind: 'unchanged' });
    expect(sent).toEqual([]);
  });

  it('on a conflict keeps what was written and takes the rest from the new profile, without sending it again', async () => {
    const newer = profile({ version: 5, homeZoneId: 'vegueta', notificationsEnabled: false, phone: '600 000 000' });
    const reason = failure(409, 'concurrent-update');
    const { workflow, sent } = setUp({ reads: [newer], updates: [reason, profile({ version: 6 })] });

    const result = await workflow.save(profile(), desired);

    const draft = { ...editable(newer), ...changed };
    expect(result).toEqual({ kind: 'conflict', profile: newer, draft, reason });
    expect(sent).toHaveLength(1);
    await workflow.save(newer, draft);
    expect(sent[1]).toEqual({ ...changed, version: 5 });
  });

  it.each([failure(0, 'network'), failure(504, 'dependency-unavailable'), failure(409, 'concurrent-update')])(
    'if the changes turn out to be there, it is a success (%s)',
    async (reason) => {
      const saved = profile({ ...changed, version: 3 });
      const { workflow, sent } = setUp({ reads: [saved], updates: [reason] });

      expect(await workflow.save(profile(), desired)).toEqual({ kind: 'saved', profile: saved });
      expect(sent).toHaveLength(1);
    },
  );

  it('if after a doubtful failure only part of the changes are there, they are not taken as saved', async () => {
    const reason = failure(0, 'network');
    const other = profile({ fullName: 'Laura S.', version: 3 });
    const { workflow } = setUp({ reads: [other], updates: [reason] });

    expect(await workflow.save(profile(), desired)).toEqual({ kind: 'not-saved', profile: other, draft: desired, reason });
  });

  it('if it cannot check either, the error is that of the save', async () => {
    const reason = failure(0, 'network');

    await expect(setUp({ reads: [failure(503, 'dependency-unavailable')], updates: [reason] }).workflow.save(profile(), desired)).rejects.toBe(reason);
  });

  it.each([failure(401, 'unauthorized', { closedSession: true }), new CancelledError(), new TypeError('bug')])(
    'unless the check says something more important (%s)',
    async (error) => {
      await expect(setUp({ reads: [error], updates: [failure(0, 'network')] }).workflow.save(profile(), desired)).rejects.toBe(error);
    },
  );

  it.each([failure(403, 'forbidden'), failure(409, 'invalid-state-transition'), new CancelledError()])(
    'a clear refusal is not checked (%s)',
    async (error) => {
      const { workflow, reads } = setUp({ updates: [error] });

      await expect(workflow.save(profile(), desired)).rejects.toBe(error);
      expect(reads()).toBe(0);
    },
  );
});
