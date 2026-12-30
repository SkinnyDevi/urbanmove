/** Esperas cancelables y catálogo de zonas compartido: abandonar una pantalla no afecta a las demás. */
import { describe, expect, it } from 'vitest';
import { CancelledError } from '../../src/application/apiError';
import { abortableWithin, every, sleep } from '../../src/application/waiting';
import { ZoneDirectory, zoneName } from '../../src/application/zoneDirectory';
import type { Zone } from '../../src/domain/fleet';
import { ManualTime } from '../doubles';
import { zone } from '../fixtures';

describe('sleep', () => {
  it('ends when the time has passed', async () => {
    const time = new ManualTime();
    let awake = false;
    void sleep(time, 1000).then(() => (awake = true));

    await time.advance(999);
    expect(awake).toBe(false);
    await time.advance(1);
    expect(awake).toBe(true);
  });

  it('is cancelled by the signal, before or during the wait, and leaves no timer behind', async () => {
    const time = new ManualTime();
    const leaving = new AbortController();
    const during = sleep(time, 1000, leaving.signal);

    leaving.abort();

    await expect(during).rejects.toThrow(CancelledError);
    await expect(sleep(time, 1000, leaving.signal)).rejects.toThrow(CancelledError);
    expect(time.pendingTasks()).toBe(0);
  });
});

describe('shorter signal', () => {
  it('is aborted with the one of the screen, also if that was already aborted', () => {
    const leaving = new AbortController();
    const list = abortableWithin(leaving.signal);
    expect(list.signal.aborted).toBe(false);

    leaving.abort();

    expect(list.signal.aborted).toBe(true);
    expect(abortableWithin(leaving.signal).signal.aborted).toBe(true);
  });

  it('can end before the screen without affecting it', () => {
    const leaving = new AbortController();

    abortableWithin(leaving.signal).abort();

    expect(leaving.signal.aborted).toBe(false);
  });
});

describe('periodic task', () => {
  it('repeats until the signal is aborted, also from inside the task', async () => {
    const time = new ManualTime();
    const leaving = new AbortController();
    let ticks = 0;
    every(time, { ms: 1000, signal: leaving.signal }, () => ++ticks === 3 && leaving.abort());

    await time.advance(2500);
    expect(ticks).toBe(2);
    await time.advance(10_000);
    expect(ticks).toBe(3);
    expect(time.pendingTasks()).toBe(0);
  });

  it('stops between ticks and never starts with an aborted signal', async () => {
    const time = new ManualTime();
    const leaving = new AbortController();
    let ticks = 0;
    every(time, { ms: 1000, signal: leaving.signal }, () => ticks++);

    await time.advance(1000);
    leaving.abort();
    every(time, { ms: 1000, signal: leaving.signal }, () => ticks++);
    await time.advance(5000);

    expect(ticks).toBe(1);
    expect(time.pendingTasks()).toBe(0);
  });

  it('goes on after a tick that fails, without hiding its error', async () => {
    const time = new ManualTime();
    let ticks = 0;
    every(time, { ms: 1000, signal: new AbortController().signal }, () => {
      if (++ticks === 1) {
        throw new Error('first tick');
      }
    });

    await expect(time.advance(1000)).rejects.toThrow('first tick');
    await time.advance(2000);

    expect(ticks).toBe(3);
  });
});

describe('zone directory', () => {
  it('asks for the zones only once', async () => {
    let requests = 0;
    const zones = new ZoneDirectory({ all: async () => (requests++, [zone()]) });

    await Promise.all([zones.all(), zones.all()]);
    await zones.all();

    expect(requests).toBe(1);
  });

  it('asks again after a failure', async () => {
    const answers = [Promise.reject(new Error('down')), Promise.resolve([zone()])];
    const zones = new ZoneDirectory({ all: () => answers.shift()! });

    await expect(zones.all()).rejects.toThrow('down');
    await expect(zones.all()).resolves.toEqual([zone()]);
  });

  it('forgotten, it asks again, and the late failure of the old request does not undo the new one', async () => {
    const requests: Array<{ resolve: (zones: Zone[]) => void; reject: (error: Error) => void }> = [];
    const zones = new ZoneDirectory({ all: () => new Promise((resolve, reject) => requests.push({ resolve, reject })) });
    const old = zones.all();

    zones.forget();
    const current = zones.all();
    requests[0].reject(new Error('session over'));
    await expect(old).rejects.toThrow('session over');
    requests[1].resolve([zone()]);

    await expect(current).resolves.toEqual([zone()]);
    await zones.all();
    expect(requests).toHaveLength(2);
  });

  it('a screen that leaves does not cancel the request the others are waiting for', async () => {
    let answer: (zones: Zone[]) => void = () => undefined;
    const zones = new ZoneDirectory({ all: () => new Promise((resolve) => (answer = resolve)) });
    const leaving = new AbortController();
    const abandoned = zones.all({ signal: leaving.signal });
    const waiting = zones.all();

    leaving.abort();
    answer([zone()]);

    await expect(abandoned).rejects.toThrow(CancelledError);
    await expect(waiting).resolves.toEqual([zone()]);
  });

  it('names a zone, or shows its id when it is not in the catalogue', () => {
    expect(zoneName([zone()], 'tafira')).toBe('Campus de Tafira (ULPGC)');
    expect(zoneName([zone()], 'triana')).toBe('triana');
  });
});
