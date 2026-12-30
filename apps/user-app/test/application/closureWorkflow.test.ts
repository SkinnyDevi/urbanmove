/** Baja de la cuenta: el orden de los pasos, lo que la impide, y que siempre se pueda terminar si se queda a medias. */
import { describe, expect, it } from 'vitest';
import type { CancelResult, CurrentTrip } from '../../src/application/activeTrip';
import { ApiError, CancelledError, UserFacingError } from '../../src/application/apiError';
import { ClosureWorkflow } from '../../src/application/closureWorkflow';
import type { Problem } from '../../src/application/problem';
import type { UserAccount } from '../../src/domain/account';
import type { Page } from '../../src/domain/fleet';
import type { Profile } from '../../src/domain/profile';
import type { ActiveRide } from '../../src/domain/ride';
import { sessionFromToken } from '../../src/domain/session';
import { ManualTime, settle } from '../doubles';
import { account, activeReservation, activeRide, cancelledReservation, jwt, page, profile, USER_ID } from '../fixtures';

const failure = (status: number, kind: Exclude<Problem['kind'], 'validation'>) =>
  new ApiError({ status, problem: { kind }, correlationId: 'c' });

const RIDING: CurrentTrip = { kind: 'riding', ride: activeRide() };
const RESERVED: CurrentTrip = { kind: 'reserved', reservation: activeReservation() };
const FREE: CurrentTrip = { kind: 'none' };
const CANCELLED: CancelResult = { kind: 'cancelled', reservation: cancelledReservation() };

const user = sessionFromToken(jwt());
const admin = sessionFromToken(jwt({ roles: ['user', 'admin'] }));
const me = account({ roles: ['user', 'admin'] });
const colleague = account({ userId: 'usr-0001', roles: ['admin'] });

interface Script {
  trips?: Array<CurrentTrip | Error>;
  cancels?: Array<CancelResult | Error>;
  convertedRide?: ActiveRide | null;
  admins?: Array<Page<UserAccount> | Error>;
  erase?: Error[];
  close?: Error[];
  profileReads?: Array<Profile | Error>;
  marked?: boolean;
}

/** Apunta en `log` todo lo que hace la baja, en orden. */
function setUp({ trips = [FREE], cancels = [], convertedRide = null, admins = [], erase = [], close = [], profileReads = [], marked }: Script = {}) {
  const time = new ManualTime();
  const log: string[] = [];
  const signals = new Set<AbortSignal | undefined>();
  const marks = new Set<string>(marked ? [USER_ID] : []);
  const take = <T>(what: string, options: { signal?: AbortSignal } | undefined, answers: Array<T | Error>): T => {
    log.push(what);
    signals.add(options?.signal);
    const answer = answers.shift();
    if (answer instanceof Error) {
      throw answer;
    }
    return answer as T;
  };
  const closure = new ClosureWorkflow({
    activeTrip: {
      current: async (_userId, options) => take('trip?', options, trips.length > 1 ? trips : [trips[0]]),
      cancel: async (id, _reason, options) => take(`cancel ${id}`, options, cancels),
      awaitRide: async (_userId, options) => take('await ride', options, [convertedRide]),
      // Como el de verdad: lo anotado es lo siguiente que responde `current`.
      record: (trip) => void trips.splice(0, trips.length, trip),
    },
    accounts: {
      activeAdmins: async (cursor, options) => take(`admins ${cursor ?? 'first'}`, options, admins),
      closeMine: async (options) => take<void>('close account', options, close),
    },
    profiles: {
      eraseMine: async (options) => take<void>('erase profile', options, erase),
      mine: async (options) => take('profile?', options, profileReads.length > 0 ? profileReads : [profile()]),
    },
    marks: {
      mark: (id) => (log.push('mark'), void marks.add(id)),
      isMarked: (id) => marks.has(id),
      clear: (id) => (log.push('clear mark'), void marks.delete(id)),
    },
    session: { close: (reason) => void log.push(`session: ${reason}`) },
    scheduler: time,
  });
  return { closure, time, log, signals, isPending: () => closure.isPending(USER_ID) };
}

const DELETION = ['mark', 'erase profile', 'mark', 'close account', 'clear mark', 'session: account-closed'];

describe('closing the account', () => {
  it('marks it, erases the profile, closes the account and then the session, in that order', async () => {
    const { closure, log, signals, isPending } = setUp();
    const { signal } = new AbortController();
    const steps: string[] = [];

    expect(await closure.close(user, { signal, onStep: (step) => steps.push(step) })).toEqual({ kind: 'closed' });

    expect(log).toEqual(['trip?', ...DELETION]);
    expect(steps).toEqual(['profile-erased']);
    expect([...signals]).toEqual([signal]);
    expect(isPending()).toBe(false);
  });

  it('is blocked by an active ride', async () => {
    const { closure, log, isPending } = setUp({ trips: [RIDING] });

    expect(await closure.close(user)).toEqual({ kind: 'riding' });
    expect(log).not.toContain('erase profile');
    expect(isPending()).toBe(false);
  });

  it('a ride found when resuming leaves the closure pending', async () => {
    const { closure, isPending } = setUp({ trips: [RIDING], marked: true });

    expect(await closure.close(user)).toEqual({ kind: 'riding' });
    expect(isPending()).toBe(true);
  });

  it('does not go on if the trip cannot be checked', async () => {
    const { closure, log } = setUp({ trips: [failure(503, 'dependency-unavailable')] });

    await expect(closure.close(user)).rejects.toMatchObject({ status: 503 });
    expect(log).toEqual(['trip?']);
  });
});

describe('the signal of the screen', () => {
  it('reaches every request and wait', async () => {
    const { closure, log, signals } = setUp({
      trips: [RESERVED, FREE],
      cancels: [{ kind: 'no-longer-active', currentState: 'EXPIRED' }],
      admins: [page<UserAccount>([me], 'p2'), page<UserAccount>([colleague]), page<UserAccount>([colleague])],
    });
    const { signal } = new AbortController();

    await expect(closure.close(admin, { signal })).rejects.toThrow(UserFacingError);
    await closure.close(admin, { signal });

    expect(log).toEqual(['trip?', 'admins first', 'admins p2', 'cancel res-0123', 'await ride', 'trip?', 'trip?', 'admins first', ...DELETION]);
    expect([...signals]).toEqual([signal]);
  });
});

describe('an account that is no longer there', () => {
  it('counts as closed, and the user is not left waiting for it', async () => {
    const { closure, log, isPending } = setUp({ close: [failure(404, 'not-found')] });

    expect(await closure.close(user)).toEqual({ kind: 'closed' });
    expect(log.at(-1)).toBe('session: account-closed');
    expect(isPending()).toBe(false);
  });
});

describe('with an active reservation', () => {
  it('cancels it first and looks again', async () => {
    const { closure, log } = setUp({ trips: [RESERVED, FREE], cancels: [CANCELLED] });
    const steps: string[] = [];

    await closure.close(user, { onStep: (step) => steps.push(step) });

    expect(log).toEqual(['trip?', 'cancel res-0123', 'trip?', ...DELETION]);
    expect(steps).toEqual(['reservation-cancelled', 'profile-erased']);
  });

  it('does not go on if it cannot be cancelled', async () => {
    const { closure, log } = setUp({ trips: [RESERVED], cancels: [failure(0, 'network')] });

    await expect(closure.close(user)).rejects.toMatchObject({ status: 0 });
    expect(log).not.toContain('mark');
  });

  it.each(['CONVERTED', 'CANCELLED', 'EXPIRED', undefined])(
    'if it was no longer active (%s), waits for the ride that may have ended it and is blocked by it',
    async (currentState) => {
      const { closure, log } = setUp({
        trips: [RESERVED, FREE],
        cancels: [{ kind: 'no-longer-active', currentState }],
        convertedRide: activeRide(),
      });

      expect(await closure.close(user)).toEqual({ kind: 'riding' });
      expect(log.slice(0, 4)).toEqual(['trip?', 'cancel res-0123', 'await ride', 'trip?']);
      expect(log).not.toContain('erase profile');
    },
  );

  it.each(['CONVERTED', 'CANCELLED', 'EXPIRED'])('if it was no longer active (%s) and no ride appears, stops', async (currentState) => {
    const { closure, log, isPending } = setUp({ trips: [RESERVED, FREE], cancels: [{ kind: 'no-longer-active', currentState }] });

    await expect(closure.close(user)).rejects.toThrow('Tu reserva acaba de terminar. Vuelve a intentarlo.');
    expect(log).toEqual(['trip?', 'cancel res-0123', 'await ride', 'trip?']);
    expect(isPending()).toBe(false);
  });

  it('if there is another reservation by then, cancels that one too', async () => {
    const { closure, log } = setUp({
      trips: [RESERVED, RESERVED, FREE],
      cancels: [{ kind: 'no-longer-active', currentState: 'EXPIRED' }, CANCELLED],
    });

    expect(await closure.close(user)).toEqual({ kind: 'closed' });
    expect(log.filter((step) => step === 'cancel res-0123')).toHaveLength(2);
  });

  it('and trying again, with the reservation gone, goes on', async () => {
    const { closure, log } = setUp({ trips: [RESERVED, FREE], cancels: [{ kind: 'no-longer-active', currentState: 'EXPIRED' }] });
    await expect(closure.close(user)).rejects.toThrow(UserFacingError);
    log.splice(0);

    expect(await closure.close(user)).toEqual({ kind: 'closed' });
    expect(log).toEqual(['trip?', ...DELETION]);
  });

  it('does not cancel forever', async () => {
    const { closure, log } = setUp({ trips: [RESERVED], cancels: [CANCELLED, CANCELLED, CANCELLED, CANCELLED] });

    await expect(closure.close(user)).rejects.toThrow(UserFacingError);
    expect(log.filter((step) => step === 'cancel res-0123')).toHaveLength(3);
    expect(log).not.toContain('mark');
  });
});

describe('admin accounts', () => {
  it('a token without the admin role does not ask for the admins', async () => {
    const { closure, log } = setUp();

    await closure.close(user);

    expect(log.join()).not.toContain('admins');
  });

  it('closes if there is another active admin, even in a later page', async () => {
    const { closure, log } = setUp({ admins: [page<UserAccount>([me], 'p2'), page<UserAccount>([], 'p3'), page<UserAccount>([colleague])] });

    expect(await closure.close(admin)).toEqual({ kind: 'closed' });
    expect(log).toEqual(['trip?', 'admins first', 'admins p2', 'admins p3', ...DELETION]);
  });

  it('the last one keeps its profile', async () => {
    const { closure, log, isPending } = setUp({ admins: [page<UserAccount>([me], 'p2'), page<UserAccount>([])] });

    expect(await closure.close(admin)).toEqual({ kind: 'last-admin', profileErased: false });
    expect(log).not.toContain('erase profile');
    expect(isPending()).toBe(false);
  });

  it('the last one keeps its reservation', async () => {
    const { closure, log } = setUp({ trips: [RESERVED], admins: [page<UserAccount>([me])] });

    await closure.close(admin);

    expect(log).toEqual(['trip?', 'admins first']);
  });

  it('the last one is told about its active ride, which it can finish', async () => {
    const { closure, log } = setUp({ trips: [RIDING], admins: [page<UserAccount>([me])] });

    expect(await closure.close(admin)).toEqual({ kind: 'riding' });
    expect(log).not.toContain('admins first');
  });

  it('checking it does not leave a pending closure', async () => {
    const { closure, log, isPending } = setUp({ admins: [page<UserAccount>([me])], marked: true });

    expect(await closure.close(admin)).toEqual({ kind: 'last-admin', profileErased: false });
    expect([isPending(), log]).toEqual([true, ['trip?', 'admins first']]);
  });

  it('does not go on if the admins cannot be checked', async () => {
    const { closure, log } = setUp({ admins: [page<UserAccount>([me], 'p2'), failure(503, 'dependency-unavailable')] });

    await expect(closure.close(admin)).rejects.toMatchObject({ status: 503 });
    expect(log).not.toContain('mark');
  });

  it('if identity says so at the last step, the profile is gone and the closure stays pending', async () => {
    const { closure, log, isPending } = setUp({ close: [failure(409, 'last-admin')] });

    expect(await closure.close(user)).toEqual({ kind: 'last-admin', profileErased: true, correlationId: 'c' });
    expect(log.at(-1)).toBe('close account');
    expect(isPending()).toBe(true);
  });
});

describe('a closure left half done', () => {
  it.each<[string, Script]>([
    ['erasing the profile', { erase: [failure(0, 'network')] }],
    ['closing the account', { close: [failure(0, 'network')] }],
    ['leaving the screen', { close: [new CancelledError()] }],
  ])('after failing at %s, is pending and can be finished', async (_name, script) => {
    const { closure, log, isPending } = setUp(script);
    await expect(closure.close(user)).rejects.toThrow();
    expect(isPending()).toBe(true);
    expect(log).not.toContain('session: account-closed');
    log.splice(0);

    expect(await closure.close(user)).toEqual({ kind: 'closed' });

    // Sin leer el perfil, que puede no existir ya.
    expect(log).toEqual(['trip?', ...DELETION]);
    expect(isPending()).toBe(false);
  });

  it('the account is never closed if the profile could not be erased', async () => {
    const { closure, log } = setUp({ erase: [failure(503, 'dependency-unavailable')] });

    await expect(closure.close(user)).rejects.toThrow();
    expect(log).not.toContain('close account');
  });

  it('is not one if the erasure is refused for sure', async () => {
    const { closure, isPending } = setUp({ erase: [failure(403, 'forbidden')] });

    await expect(closure.close(user)).rejects.toMatchObject({ status: 403 });
    expect(isPending()).toBe(false);
  });

  it('is still one if that happens when resuming it', async () => {
    const { closure, isPending } = setUp({ erase: [failure(403, 'forbidden')], marked: true });

    await expect(closure.close(user)).rejects.toMatchObject({ status: 403 });
    expect(isPending()).toBe(true);
  });

  it('can be left if the profile is still there after a while', async () => {
    const { closure, log, time, isPending } = setUp({ marked: true });
    const leaving = closure.abandon(USER_ID);

    await time.advance(4999);
    expect(isPending()).toBe(true);
    await time.advance(1);

    expect(await leaving).toBe(true);
    expect(isPending()).toBe(false);
    expect(log).toEqual(['profile?', 'profile?', 'clear mark']);
  });

  it.each([
    ['is not there', [failure(404, 'not-found')]],
    ['was about to be erased', [profile(), failure(404, 'not-found')]],
  ])('but not if the profile %s', async (_name, profileReads) => {
    const { closure, time, isPending } = setUp({ marked: true, profileReads });
    const leaving = closure.abandon(USER_ID);
    await time.advance(5000);

    expect(await leaving).toBe(false);
    expect(isPending()).toBe(true);
  });

  it.each([
    ['at first', [failure(503, 'dependency-unavailable')]],
    ['after a while', [profile(), failure(503, 'dependency-unavailable')]],
  ])('nor if it cannot be checked %s', async (_name, profileReads) => {
    const { closure, time, isPending } = setUp({ marked: true, profileReads });
    const outcome = expect(closure.abandon(USER_ID)).rejects.toMatchObject({ status: 503 });
    await time.advance(5000);

    await outcome;
    expect(isPending()).toBe(true);
  });

  it('leaving the screen in the meantime does not leave the closure', async () => {
    const { closure, time, isPending } = setUp({ marked: true });
    const screen = new AbortController();
    const outcome = expect(closure.abandon(USER_ID, { signal: screen.signal })).rejects.toThrow(CancelledError);
    await settle();

    screen.abort();
    await outcome;

    expect([isPending(), time.pendingTasks()]).toEqual([true, 0]);
  });
});
