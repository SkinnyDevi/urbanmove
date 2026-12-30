/** Sesión: se guarda al abrirla, se recupera al recargar y se cierra al caducar según la hora del servidor. */
import { describe, expect, it } from 'vitest';
import type { TokenStore } from '../../src/application/ports/devicePorts';
import { SessionManager, type SessionChange } from '../../src/application/sessionManager';
import { InvalidSessionError } from '../../src/domain/session';
import { ManualTime } from '../doubles';
import { jwt, NOW, USER_ID } from '../fixtures';

const HOUR = 3_600_000;

function memoryStore(saved: string | null = null): TokenStore & { saved: string | null } {
  return {
    saved,
    load() {
      return this.saved;
    },
    save(token) {
      this.saved = token;
    },
    clear() {
      this.saved = null;
    },
  };
}

function setUp({ saved = null, synchronized = true }: { saved?: string | null; synchronized?: boolean } = {}) {
  const tokens = memoryStore(saved);
  const time = new ManualTime(NOW, synchronized);
  const session = new SessionManager({ tokens, clock: time, scheduler: time });
  const changes: SessionChange[] = [];
  session.subscribe((change) => changes.push(change));
  return { tokens, time, session, changes };
}

describe('opening the session', () => {
  it('saves the token and announces it', () => {
    const { tokens, session, changes } = setUp();
    const token = jwt();

    const opened = session.open(token);

    expect(opened.userId).toBe(USER_ID);
    expect(session.current()).toBe(opened);
    expect(session.token()).toBe(token);
    expect(tokens.saved).toBe(token);
    expect(changes).toEqual([{ kind: 'opened', session: opened }]);
  });

  it('refuses a token that is useless for this app and keeps nothing', () => {
    const { tokens, session, changes } = setUp();

    expect(() => session.open(jwt({ roles: ['maintenance'] }))).toThrow(InvalidSessionError);
    expect(() => session.open(jwt({ exp: NOW.getTime() / 1000 }))).toThrow(/caducado/);
    expect([session.current(), tokens.saved, changes]).toEqual([null, null, []]);
  });
});

describe('restoring the session', () => {
  it('recovers the saved one', () => {
    const { session, changes } = setUp({ saved: jwt() });

    expect(session.restore()?.userId).toBe(USER_ID);
    expect(changes).toHaveLength(1);
  });

  it('discards a token that cannot be read, and does nothing without one', () => {
    const damaged = setUp({ saved: 'garbage' });

    expect(damaged.session.restore()).toBeNull();
    expect(damaged.tokens.saved).toBeNull();
    expect(setUp().session.restore()).toBeNull();
  });

  it('a phone with the wrong time does not lose its session before hearing from the server', async () => {
    const { session, time } = setUp({ saved: jwt({ exp: NOW.getTime() / 1000 - 3600 }), synchronized: false });

    expect(session.restore()).not.toBeNull();
    await time.advance(HOUR);

    expect(session.current()).not.toBeNull();
  });
});

describe('closing the session', () => {
  it('forgets the token and announces the reason only once', () => {
    const { session, tokens, time, changes } = setUp();
    session.open(jwt());

    session.close('logout');
    session.close('expired');

    expect([session.current(), session.token(), tokens.saved]).toEqual([null, null, null]);
    expect(changes.slice(1)).toEqual([{ kind: 'closed', reason: 'logout' }]);
    expect(time.pendingTasks()).toBe(0);
  });

  it('happens by itself when the token expires, and not before', async () => {
    const { session, time, changes } = setUp();
    session.open(jwt({ exp: (NOW.getTime() + HOUR) / 1000 }));

    await time.advance(HOUR - 1);
    expect(session.current()).not.toBeNull();
    await time.advance(1);

    expect(session.current()).toBeNull();
    expect(changes.at(-1)).toEqual({ kind: 'closed', reason: 'expired' });
  });

  it('is noticed within half a minute when the estimated server time jumps forward', async () => {
    const time = new ManualTime();
    let correction = 0;
    const clock = { now: () => new Date(time.now().getTime() + correction), isSynchronized: () => true };
    const session = new SessionManager({ tokens: memoryStore(), clock, scheduler: time });
    session.open(jwt({ exp: (NOW.getTime() + HOUR) / 1000 }));

    correction = 2 * HOUR;
    await time.advance(30_000);

    expect(session.current()).toBeNull();
  });

  it('opening another session stops watching the expiry of the previous one', async () => {
    const { session, time } = setUp();
    session.open(jwt({ exp: (NOW.getTime() + 10_000) / 1000 }));

    session.open(jwt({ sub: 'usr-next', exp: (NOW.getTime() + HOUR) / 1000 }));
    expect(time.pendingTasks()).toBe(1);
    await time.advance(20_000);

    expect(session.current()?.userId).toBe('usr-next');
  });

  it('a token without expiry leaves no timer', () => {
    const { session, time } = setUp();

    session.open(jwt({ exp: undefined }));

    expect(time.pendingTasks()).toBe(0);
  });

  it('follows a 401 for the current token, and ignores the late answer to a previous one', () => {
    const { session, changes } = setUp();
    const previous = jwt({ sub: 'usr-previous' });
    session.open(previous);
    session.close('logout');
    const current = jwt();
    session.open(current);

    expect(session.reject(previous)).toBe(false);
    expect(session.current()).not.toBeNull();
    expect(session.reject(current)).toBe(true);

    expect(changes.at(-1)).toEqual({ kind: 'closed', reason: 'rejected' });
  });

  it('no longer tells whoever unsubscribed', () => {
    const { session } = setUp();
    let told = 0;
    session.subscribe(() => told++)();

    session.open(jwt());

    expect(told).toBe(0);
  });
});
