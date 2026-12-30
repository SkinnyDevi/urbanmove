/** Adaptadores de history e incidents: historial vacío y cancelación de cualquiera de sus peticiones. */
import { describe, expect, it } from 'vitest';
import { ApiError, CancelledError } from '../../src/application/apiError';
import type { RequestOptions } from '../../src/application/ports/devicePorts';
import { HttpActivity, HttpIncidents } from '../../src/infrastructure/activityApis';
import type { HttpClient } from '../../src/infrastructure/httpClient';
import { hangingReply, httpClient, problem } from '../doubles';
import { USER_ID } from '../fixtures';

type Use = (http: HttpClient, options: RequestOptions) => Promise<unknown>;

describe('activity adapters', () => {
  it('somebody unknown to history has an empty history', async () => {
    const { http } = httpClient([problem(404, 'not-found')]);

    await expect(new HttpActivity(http).ofUser({ userId: USER_ID })).resolves.toEqual({ items: [], nextCursor: null });
  });

  it('any other failure of history is still a failure', async () => {
    const { http } = httpClient([problem(403, 'forbidden')]);

    await expect(new HttpActivity(http).ofUser({ userId: USER_ID })).rejects.toThrow(ApiError);
  });

  it('an incident that does not exist is a failure', async () => {
    const { http } = httpClient([problem(404, 'not-found')]);

    await expect(new HttpIncidents(http).byId('inc-1')).rejects.toMatchObject({ problem: { kind: 'not-found' } });
  });

  it.each<[string, Use]>([
    ['activity', (http, options) => new HttpActivity(http).ofUser({ userId: USER_ID }, options)],
    ['an incident', (http, options) => new HttpIncidents(http).byId('inc-1', options)],
    ['incidents', (http, options) => new HttpIncidents(http).list({ userId: USER_ID }, options)],
    [
      'report',
      (http, options) => new HttpIncidents(http).report({ vehicleId: 'veh-1', type: 'BREAKDOWN', description: 'x' }, 'key', options),
    ],
  ])('%s: the request is cancelled when the user leaves the screen', async (_name, use) => {
    const { http, calls } = httpClient([hangingReply]);
    const leaving = new AbortController();
    const result = use(http, { signal: leaving.signal });

    leaving.abort();

    await expect(result).rejects.toThrow(CancelledError);
    expect(calls[0].init.signal?.aborted).toBe(true);
  });
});
