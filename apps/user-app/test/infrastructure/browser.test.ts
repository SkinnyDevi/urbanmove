/** Lo que se toma del navegador: hora del servidor, almacenamiento, esperas, identificadores y ubicación. */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { CancelledError } from '../../src/application/apiError';
import { BrowserLocator, BrowserScheduler, uuidV4 } from '../../src/infrastructure/browserDevice';
import { StoredClosureMarks, StoredPendingTrip, StoredToken, TolerantStorage } from '../../src/infrastructure/browserStorage';
import { ServerClock } from '../../src/infrastructure/serverClock';
import { ManualTime } from '../doubles';
import { NOW } from '../fixtures';

const HOUR = 3_600_000;

describe('server clock', () => {
  /** Dispositivo cuyo reloj va `error` ms adelantado; `ask` simula una respuesta y devuelve el error de la hora estimada. */
  function phone(error: number) {
    const real = { time: NOW.getTime() };
    const device = { error };
    const clock = new ServerClock(() => real.time + device.error);
    const ask = (roundTripMs: number) => {
      const sentAt = clock.localNow();
      real.time += roundTripMs / 2;
      const date = new Date(real.time).toUTCString();
      real.time += roundTripMs / 2;
      clock.observe(date, sentAt, clock.localNow());
      return clock.now().getTime() - real.time;
    };
    return { clock, device, real, ask };
  }

  it('is the local time until the server answers', () => {
    const { clock, real } = phone(9 * HOUR);

    expect(clock.isSynchronized()).toBe(false);
    expect(clock.now().getTime()).toBe(real.time + 9 * HOUR);
  });

  it.each([9 * HOUR, -9 * HOUR, 0])('corrects a phone that is %i ms off to within a second', (error) => {
    const { clock, ask } = phone(error);

    expect(Math.abs(ask(200))).toBeLessThanOrEqual(600);
    expect(clock.isSynchronized()).toBe(true);
  });

  it('gets more precise with every response, and a slow one does not spoil it', () => {
    const { real, ask } = phone(HOUR);
    for (const pause of [0, 130, 770, 340, 610, 90, 450]) {
      real.time += pause;
      ask(40);
    }

    expect(Math.abs(ask(3000))).toBeLessThan(200);
  });

  it('starts again if the clock of the phone is changed', () => {
    const { device, ask } = phone(0);
    ask(100);

    device.error = -2 * HOUR;

    expect(Math.abs(ask(100))).toBeLessThanOrEqual(600);
  });

  it('ignores an answer received before it was asked for: the clock of the phone went back meanwhile', () => {
    const { clock } = phone(0);
    const sentAt = clock.localNow();

    clock.observe(NOW.toUTCString(), sentAt, sentAt - 1);

    expect(clock.isSynchronized()).toBe(false);
  });

  it.each([null, '', 'not a date'])('ignores the Date header %s', (header) => {
    const { clock } = phone(HOUR);

    clock.observe(header, clock.localNow(), clock.localNow());

    expect(clock.isSynchronized()).toBe(false);
  });
});

describe('storage', () => {
  // Node 26 tapa el localStorage de jsdom con el suyo: aquí basta con un Storage de verdad cualquiera.
  beforeEach(() => sessionStorage.clear());

  it('keeps the token, and a closure mark per user that survives a reload', () => {
    const token = new StoredToken(new TolerantStorage(() => sessionStorage));
    const marks = () => new StoredClosureMarks(new TolerantStorage(() => sessionStorage));
    token.save('the-token');
    marks().mark('usr-1');

    expect(sessionStorage.getItem('urbanmove.user.token')).toBe('the-token');
    expect(token.load()).toBe('the-token');
    expect([marks().isMarked('usr-1'), marks().isMarked('usr-2')]).toEqual([true, false]);

    token.clear();
    marks().clear('usr-1');
    expect([token.load(), marks().isMarked('usr-1')]).toEqual([null, false]);
    expect(sessionStorage).toHaveLength(0);
  });

  it('keeps in the tab the trip that has been asked for, until it is cleared', () => {
    const store = () => new StoredPendingTrip(new TolerantStorage(() => sessionStorage));
    expect(store().load('usr-1')).toBeNull();

    store().save({ userId: 'usr-1', goal: 'riding', until: 1000 });
    expect([store().load('usr-1'), store().load('usr-2')]).toEqual([{ userId: 'usr-1', goal: 'riding', until: 1000 }, null]);

    store().clear('usr-2');
    expect(store().load('usr-1')).not.toBeNull();
    store().clear('usr-1');
    expect(store().load('usr-1')).toBeNull();
    expect(sessionStorage).toHaveLength(0);
  });

  const savedUntil = (until: string) => `{"goal":"riding","until":${until}}`;
  it.each(['not json', 'null', '[]', '{}', '{"goal":"flying","until":1}', savedUntil('null'), savedUntil('1e999')])(
    'a pending trip that cannot be understood is like none: %s',
    (saved) => {
      sessionStorage.setItem('urbanmove.user.pendingTrip.usr-1', saved);

      expect(new StoredPendingTrip(new TolerantStorage(() => sessionStorage)).load('usr-1')).toBeNull();
    },
  );

  it('works in memory when the browser blocks it', () => {
    const blocked = new TolerantStorage(() => {
      throw new DOMException('denied', 'SecurityError');
    });

    blocked.set('a', '1');
    expect(blocked.get('a')).toBe('1');
    expect(blocked.get('b')).toBeNull();
    blocked.remove('a');
    expect(blocked.get('a')).toBeNull();
  });

  it('sees what another tab removed', () => {
    const storage = new TolerantStorage(() => sessionStorage);
    storage.set('a', '1');

    sessionStorage.removeItem('a');

    expect(storage.get('a')).toBeNull();
  });
});

describe('scheduler', () => {
  const THIRTY_DAYS = 30 * 24 * HOUR;

  beforeEach(() => void vi.useFakeTimers());
  afterEach(() => void vi.useRealTimers());

  it('runs the task once, unless it is cancelled', () => {
    const scheduler = new BrowserScheduler();
    const task = vi.fn();
    const cancelled = vi.fn();
    scheduler.after(1000, task);
    scheduler.after(1000, cancelled)();

    vi.advanceTimersByTime(999);
    expect(task).not.toHaveBeenCalled();
    vi.advanceTimersByTime(5000);
    expect(task).toHaveBeenCalledTimes(1);
    expect(cancelled).not.toHaveBeenCalled();
  });

  it('supports waits longer than the maximum of setTimeout, also when cancelled halfway', () => {
    const scheduler = new BrowserScheduler();
    const task = vi.fn();
    const cancelled = vi.fn();
    scheduler.after(THIRTY_DAYS, task);
    const cancel = scheduler.after(THIRTY_DAYS, cancelled);

    vi.advanceTimersByTime(THIRTY_DAYS - 1);
    expect(task).not.toHaveBeenCalled();
    cancel();
    vi.advanceTimersByTime(1);

    expect(task).toHaveBeenCalledTimes(1);
    expect(cancelled).not.toHaveBeenCalled();
  });
});

describe('uuid', () => {
  const V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

  it('is a v4, also without randomUUID (plain HTTP outside localhost)', () => {
    const fallback = { getRandomValues: (array: Uint8Array<ArrayBuffer>) => globalThis.crypto.getRandomValues(array) } as unknown as Crypto;

    expect(uuidV4()).toMatch(V4);
    expect(uuidV4(fallback)).toMatch(V4);
  });
});

describe('location', () => {
  const answering = (answer: (ok: PositionCallback, failed: PositionErrorCallback) => void, time = new ManualTime()) =>
    new BrowserLocator({ getCurrentPosition: (ok, failed) => answer(ok, failed!) }, time);

  it('is approximate', async () => {
    const coords = { latitude: 28.07251234, longitude: -15.45149876 } as GeolocationCoordinates;

    await expect(answering((ok) => ok({ coords } as GeolocationPosition)).locate()).resolves.toEqual({ lat: 28.0725, lon: -15.4515 });
  });

  it('is null when it is denied or the browser does not offer it', async () => {
    await expect(answering((_ok, failed) => failed({} as GeolocationPositionError)).locate()).resolves.toBeNull();
    await expect(new BrowserLocator(undefined, new ManualTime()).locate()).resolves.toBeNull();
  });

  it('is null when nobody answers the permission dialog, after leaving time to read it', async () => {
    const time = new ManualTime();
    let answered = false;
    const waiting = answering(() => undefined, time).locate();
    void waiting.then(() => (answered = true));

    await time.advance(29_999);
    expect(answered).toBe(false);
    await time.advance(1);

    await expect(waiting).resolves.toBeNull();
  });

  it('stops waiting when the user leaves the screen, and leaves no timer behind', async () => {
    const time = new ManualTime();
    const leaving = new AbortController();
    const waiting = answering(() => undefined, time).locate({ signal: leaving.signal });

    leaving.abort();

    await expect(waiting).rejects.toThrow(CancelledError);
    expect(time.pendingTasks()).toBe(0);
  });
});
