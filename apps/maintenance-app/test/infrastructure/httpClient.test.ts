/** Cliente HTTP con un fetch falso: cabeceras, errores RFC 7807, timeout y reintentos solo en fallos transitorios. */
import { describe, expect, it } from 'vitest';
import { ApiError } from '../../src/application/apiError';
import { HttpClient } from '../../src/infrastructure/httpClient';
import { HttpMaintenanceOrders } from '../../src/infrastructure/httpApis';
import { uuidV4 } from '../../src/infrastructure/ids';
import { fakeFetch, json } from '../fixtures';

const noWait = async () => undefined;

function client(responses: Array<Response | Error>, options = { timeoutMs: 3000, attempts: 3, baseDelayMs: 300 }) {
  const fake = fakeFetch(responses);
  const pauses: number[] = [];
  const http = new HttpClient(fake.fetch, () => 'the-token', () => 'corr-1', options, async (ms) => { pauses.push(ms); }, () => 0.5);
  return { http, calls: fake.calls, pauses };
}

describe('http client', () => {
  it('sends the token, the correlationId and the Idempotency-Key', async () => {
    const { http, calls } = client([json(200, { ok: true })]);

    await http.send({ method: 'POST', path: '/api/x', body: { a: 1 }, idempotencyKey: 'key-1', query: { zoneId: 'tafira', cursor: undefined } });

    expect(calls[0].url).toBe('/api/x?zoneId=tafira');
    expect(calls[0].init.headers).toMatchObject({
      Authorization: 'Bearer the-token',
      'X-Correlation-Id': 'corr-1',
      'Idempotency-Key': 'key-1',
      'Content-Type': 'application/json',
    });
    expect(calls[0].init.body).toBe('{"a":1}');
  });

  it('turns a problem+json into an ApiError with its fields', async () => {
    const problem = { type: '/problems/active-order-exists', title: 'Conflict', status: 409, detail: 'Ya hay una',
      correlationId: 'corr-server', existingOrderId: 'mnt-7' };
    const { http, calls } = client([json(409, problem, 'application/problem+json')]);

    const error = await http.send({ method: 'GET', path: '/api/x' }).catch((e: unknown) => e);

    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({ status: 409, type: '/problems/active-order-exists', correlationId: 'corr-server' });
    expect((error as ApiError).extra).toEqual({ existingOrderId: 'mnt-7' });
    expect(calls).toHaveLength(1);
  });

  it('retries 503 and network errors with growing pauses, keeping the correlationId', async () => {
    const { http, calls, pauses } = client([json(503, {}), new TypeError('Failed to fetch'), json(200, { done: 1 })]);

    expect(await http.send({ method: 'POST', path: '/api/x', idempotencyKey: 'k' })).toEqual({ done: 1 });
    expect(calls).toHaveLength(3);
    expect(pauses).toEqual([225, 450]);
    expect(calls.map((c) => (c.init.headers as Record<string, string>)['X-Correlation-Id'])).toEqual(['corr-1', 'corr-1', 'corr-1']);
  });

  it('gives up after the last attempt', async () => {
    const { http, calls } = client([json(503, {}), json(503, {}), json(503, {})]);

    await expect(http.send({ method: 'GET', path: '/api/x' })).rejects.toMatchObject({ status: 503 });
    expect(calls).toHaveLength(3);
  });

  it('aborts a request that takes longer than the timeout', async () => {
    const hanging = (_url: string, init: RequestInit) =>
      new Promise<Response>((_resolve, reject) => init.signal?.addEventListener('abort', () => reject(new DOMException('aborted'))));
    const http = new HttpClient(hanging, () => null, () => 'corr-1', { timeoutMs: 20, attempts: 1, baseDelayMs: 1 }, noWait);

    await expect(http.send({ method: 'GET', path: '/api/x' })).rejects.toMatchObject({ status: 0, detail: 'timeout' });
  });

  it('the maintenance adapter builds the contract paths and the status filter', async () => {
    const { http, calls } = client([json(200, { items: [] }), json(200, {})]);
    const orders = new HttpMaintenanceOrders(http);

    await orders.list({ statuses: ['PENDING', 'WITHDRAWN'], technicianId: 'usr-1' });
    await orders.act('mnt-1', 'return-to-service', { zoneId: 'tafira' }, 'key-9');

    expect(calls[0].url).toBe('/api/maintenance/maintenance-orders?status=PENDING%2CWITHDRAWN&technicianId=usr-1&limit=20');
    expect(calls[1].url).toBe('/api/maintenance/maintenance-orders/mnt-1/return-to-service');
  });
});

describe('uuid', () => {
  it('works without randomUUID (plain HTTP outside localhost)', () => {
    const fallback = { getRandomValues: (array: Uint8Array<ArrayBuffer>) => globalThis.crypto.getRandomValues(array) } as unknown as Crypto;

    expect(uuidV4(fallback)).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
  });
});
