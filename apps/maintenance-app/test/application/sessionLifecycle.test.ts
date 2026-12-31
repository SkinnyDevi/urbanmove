/** Ciclo de la sesión con reloj, temporizador y pantallas falsos: lo que queda de una sesión anterior no toca la nueva. */
import { describe, expect, it } from 'vitest';
import { SessionLifecycle } from '../../src/application/sessionLifecycle';
import type { Session } from '../../src/domain/session';
import { jwt, technicianSession } from '../fixtures';

const NOW = new Date('2026-11-29T10:00:00.000Z');
const HOUR_MS = 3_600_000;
const EXPIRED = 'La sesión ha caducado. Vuelve a entrar.';

type Screen = { app: Session } | { login: string | undefined };

function fakeTimer() {
  const pending = new Set<{ task: () => void; ms: number }>();
  return {
    pending,
    delays: () => [...pending].map(({ ms }) => ms),
    fireAll: () => [...pending].forEach((entry) => {
      pending.delete(entry);
      entry.task();
    }),
    schedule: (task: () => void, ms: number) => {
      const entry = { task, ms };
      pending.add(entry);
      return () => void pending.delete(entry);
    },
  };
}

function setUp(saved: string | null = null) {
  const timer = fakeTimer();
  const screens: Screen[] = [];
  const stored = { token: saved };
  const lifecycle = new SessionLifecycle({
    store: {
      load: () => stored.token,
      save: (token) => { stored.token = token; },
      clear: () => { stored.token = null; },
    },
    timer,
    now: () => NOW,
    screens: {
      showApp: (session) => void screens.push({ app: session }),
      showLogin: (message) => void screens.push({ login: message }),
    },
  });
  return { lifecycle, timer, screens, stored };
}

function sessionFor(hours: number, token = `token-${hours}h`): Session {
  return technicianSession({ token, expiresAt: new Date(NOW.getTime() + hours * HOUR_MS) });
}

describe('opening a session', () => {
  it('saves the token, shows the app and expires on time', () => {
    const { lifecycle, timer, screens, stored } = setUp();
    const session = sessionFor(8);

    lifecycle.open(session);

    expect(stored.token).toBe('token-8h');
    expect(screens).toEqual([{ app: session }]);
    expect(timer.delays()).toEqual([8 * HOUR_MS]);

    timer.fireAll();

    expect(stored.token).toBeNull();
    expect(screens.at(-1)).toEqual({ login: EXPIRED });
  });

  it.each([
    ['has no expiry', technicianSession()],
    ['expires later than setTimeout can wait', sessionFor(24 * 25)],
  ])('sets no timer when the session %s', (_name, session) => {
    const { lifecycle, timer, screens } = setUp();

    lifecycle.open(session);

    expect(screens).toEqual([{ app: session }]);
    expect(timer.pending.size).toBe(0);
  });
});

describe('leaving and entering again', () => {
  it('leaving cancels the expiry timer and deletes the token', () => {
    const { lifecycle, timer, screens, stored } = setUp();
    lifecycle.open(sessionFor(1));

    lifecycle.close();

    expect(timer.pending.size).toBe(0);
    expect(stored.token).toBeNull();
    expect(screens.at(-1)).toEqual({ login: undefined });
  });

  it('the expiry timer of the previous session does not close the new one', () => {
    const { lifecycle, timer, screens, stored } = setUp();
    const next = technicianSession({ token: 'next' });
    lifecycle.open(sessionFor(1));
    lifecycle.close();
    lifecycle.open(next);

    timer.fireAll();

    expect(screens.at(-1)).toEqual({ app: next });
    expect(stored.token).toBe('next');
  });

  it('opening a session over another one leaves only the timer of the new one', () => {
    const { lifecycle, timer } = setUp();
    lifecycle.open(sessionFor(1));

    lifecycle.open(sessionFor(8));

    expect(timer.delays()).toEqual([8 * HOUR_MS]);
  });
});

describe('a 401 from a service', () => {
  it('ends the current session, its timer and its token, and says why', () => {
    const { lifecycle, timer, screens, stored } = setUp();
    const session = sessionFor(8);
    lifecycle.open(session);

    lifecycle.expire(session);

    expect(screens.at(-1)).toEqual({ login: EXPIRED });
    expect(stored.token).toBeNull();
    expect(timer.pending.size).toBe(0);
  });

  it('is ignored when it belongs to the previous session, even if both tokens are identical', () => {
    const { lifecycle, timer, screens, stored } = setUp();
    const previous = sessionFor(8, 'same-second');
    const current = sessionFor(8, 'same-second');
    lifecycle.open(previous);
    lifecycle.close();
    lifecycle.open(current);

    lifecycle.expire(previous);

    expect(screens).toHaveLength(3);
    expect((screens[2] as { app: Session }).app).toBe(current);
    expect(stored.token).toBe('same-second');
    expect(timer.pending.size).toBe(1);
  });

  it('is ignored on the login screen, so that the email being typed is not lost', () => {
    const { lifecycle, screens } = setUp();
    const session = sessionFor(8);
    lifecycle.open(session);
    lifecycle.close();
    const before = screens.length;

    lifecycle.expire(session);

    expect(screens).toHaveLength(before);
  });
});

describe('restoring on page load', () => {
  const inAnHour = (NOW.getTime() + HOUR_MS) / 1000;

  it('opens a saved session that is still valid', () => {
    const token = jwt({ sub: 'usr-tecnico-01', roles: ['maintenance'], exp: inAnHour });
    const { lifecycle, timer, screens, stored } = setUp(token);

    lifecycle.restore();

    expect(screens).toEqual([{ app: expect.objectContaining({ token, technicianId: 'usr-tecnico-01' }) }]);
    expect(stored.token).toBe(token);
    expect(timer.delays()).toEqual([HOUR_MS]);
  });

  it.each([
    ['expired', jwt({ sub: 'usr-tecnico-01', roles: ['maintenance'], exp: NOW.getTime() / 1000 - 1 }), EXPIRED],
    ['unreadable', 'not-a-jwt', undefined],
    ['without the maintenance role', jwt({ sub: 'usr-7', roles: ['admin'], exp: inAnHour }), undefined],
  ])('deletes a saved session that is %s and shows the login', (_name, token, message) => {
    const { lifecycle, screens, stored } = setUp(token);

    lifecycle.restore();

    expect(stored.token).toBeNull();
    expect(screens).toEqual([{ login: message }]);
  });

  it('shows the login without a message when nothing is saved', () => {
    const { lifecycle, screens } = setUp();

    lifecycle.restore();

    expect(screens).toEqual([{ login: undefined }]);
  });
});
