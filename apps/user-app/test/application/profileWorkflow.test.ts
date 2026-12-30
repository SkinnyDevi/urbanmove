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

  it('waits for a profile that has just been created, saying so once', async () => {
    const { workflow, time, reads } = setUp({ reads: [notYet(), notYet(), profile()] });
    let preparing = 0;
    const loading = workflow.load({ onPreparing: () => preparing++ });

    await settle();
    expect([preparing, reads()]).toEqual([1, 1]);
    await time.advance(3000);

    expect(await loading).toEqual({ kind: 'found', profile: profile() });
    expect([preparing, reads(), time.pendingTasks()]).toEqual([1, 3, 0]);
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

    expect(await workflow.save({ profile: profile() }, desired)).toEqual({ kind: 'saved', profile: saved });
    expect(sent).toEqual([{ ...changed, version: 2 }]);
    expect(reads()).toBe(0);
  });

  it('sends nothing if nothing changes', async () => {
    const { workflow, sent } = setUp();

    expect(await workflow.save({ profile: profile() }, editable(profile()))).toEqual({ kind: 'unchanged' });
    expect(sent).toEqual([]);
  });

  it('on a conflict keeps what was written and takes the rest from the new profile, without sending it again', async () => {
    const newer = profile({ version: 5, homeZoneId: 'vegueta', notificationsEnabled: false, phone: '600 000 000' });
    const reason = failure(409, 'concurrent-update');
    const { workflow, sent } = setUp({ reads: [newer], updates: [reason, profile({ version: 6 })] });

    const result = await workflow.save({ profile: profile() }, desired);

    const draft = { ...editable(newer), ...changed };
    expect(result).toEqual({ kind: 'conflict', profile: newer, draft, reason });
    expect(sent).toHaveLength(1);
    await workflow.save({ profile: newer }, draft);
    expect(sent[1]).toEqual({ ...changed, version: 5 });
  });

  it.each([failure(0, 'network'), failure(504, 'dependency-unavailable'), failure(409, 'concurrent-update')])(
    'if the changes turn out to be there, it is a success (%s)',
    async (reason) => {
      const saved = profile({ ...changed, version: 3 });
      const { workflow, sent } = setUp({ reads: [saved], updates: [reason] });

      expect(await workflow.save({ profile: profile() }, desired)).toEqual({ kind: 'saved', profile: saved });
      expect(sent).toHaveLength(1);
    },
  );

  it('a conflict that cannot be checked is told as it is', async () => {
    const reason = failure(409, 'concurrent-update');
    const { workflow } = setUp({ reads: [failure(503, 'dependency-unavailable')], updates: [reason] });

    await expect(workflow.save({ profile: profile() }, desired)).rejects.toBe(reason);
  });

  it.each([failure(401, 'unauthorized', { closedSession: true }), new CancelledError(), new TypeError('bug')])(
    'unless the check says something more important (%s)',
    async (error) => {
      await expect(setUp({ reads: [error], updates: [failure(0, 'network')] }).workflow.save({ profile: profile() }, desired)).rejects.toBe(error);
    },
  );

  it.each([failure(403, 'forbidden'), failure(409, 'invalid-state-transition'), new CancelledError()])(
    'a clear refusal is not checked (%s)',
    async (error) => {
      const { workflow, reads } = setUp({ updates: [error] });

      await expect(workflow.save({ profile: profile() }, desired)).rejects.toBe(error);
      expect(reads()).toBe(0);
    },
  );
});

describe('a save without a clear answer', () => {
  const reason = failure(0, 'network');
  const desired = { ...editable(profile()), homeZoneId: 'vegueta' };
  const doubtful = { homeZoneId: 'vegueta' };

  it.each([reason, failure(503, 'dependency-unavailable'), failure(504, 'dependency-unavailable')])(
    'is not taken as saved nor as lost if the changes are not there (%s)',
    async (error) => {
      const { workflow } = setUp({ updates: [error] });

      const result = await workflow.save({ profile: profile() }, desired);

      expect(result).toEqual({ kind: 'unknown', profile: profile(), draft: desired, doubtful, reason: error });
    },
  );

  it('nor if only part of them are there', async () => {
    const latest = profile({ homeZoneId: 'vegueta', version: 3 });
    const { workflow } = setUp({ reads: [latest], updates: [reason] });

    const result = await workflow.save({ profile: profile() }, { ...desired, phone: null });

    expect(result).toMatchObject({ kind: 'unknown', profile: latest, draft: { homeZoneId: 'vegueta', phone: null } });
  });

  it('nor if it cannot be checked, and nothing written is lost', async () => {
    const { workflow } = setUp({ reads: [failure(503, 'dependency-unavailable')], updates: [reason] });

    const result = await workflow.save({ profile: profile() }, desired);

    expect(result).toEqual({ kind: 'unknown', profile: profile(), draft: desired, doubtful, reason });
  });

  it('going back to the old value sends it over the change that was applied late', async () => {
    const { workflow, sent } = setUp({ reads: [profile({ homeZoneId: 'vegueta', version: 3 })], updates: [profile({ version: 4 })] });

    const result = await workflow.save({ profile: profile(), doubtful }, editable(profile()));

    expect(sent).toEqual([{ homeZoneId: 'tafira', version: 3 }]);
    expect(result).toEqual({ kind: 'saved', profile: profile({ version: 4 }) });
  });

  it('is sent even if it is already there, so that the late change can no longer be applied', async () => {
    const { workflow, sent } = setUp({ updates: [profile({ version: 3 })] });

    expect(await workflow.save({ profile: profile(), doubtful }, editable(profile()))).toMatchObject({ kind: 'saved' });
    expect(sent).toEqual([{ homeZoneId: 'tafira', version: 2 }]);
  });

  it('and if that gets no answer either, finding the values there with the same version does not prove anything', async () => {
    const { workflow } = setUp({ updates: [reason] });

    const result = await workflow.save({ profile: profile(), doubtful }, editable(profile()));

    expect(result).toMatchObject({ kind: 'unknown', doubtful: { homeZoneId: 'tafira' } });
  });

  it('sends what is new too, but leaves alone what others changed', async () => {
    const latest = profile({ preferredVehicleType: 'BIKE', version: 5 });
    const { workflow, sent } = setUp({ reads: [latest], updates: [latest] });

    await workflow.save({ profile: profile(), doubtful }, { ...desired, phone: null });

    expect(sent).toEqual([{ homeZoneId: 'vegueta', phone: null, version: 5 }]);
  });

  it('sends nothing without knowing first what is there', async () => {
    const down = failure(503, 'dependency-unavailable');
    const { workflow, sent } = setUp({ reads: [down] });

    const result = await workflow.save({ profile: profile(), doubtful }, editable(profile()));

    expect(result).toMatchObject({ kind: 'unknown', reason: down, doubtful: { homeZoneId: 'tafira' } });
    expect(sent).toEqual([]);
  });

  it('a clear refusal of that reading is a failure', async () => {
    const refusal = failure(403, 'forbidden');

    await expect(setUp({ reads: [refusal] }).workflow.save({ profile: profile(), doubtful }, desired)).rejects.toBe(refusal);
  });
});
