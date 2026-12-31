/** Cliente HTTP con un fetch falso: cabeceras, errores RFC 7807, timeout, reintentos y cancelación. */
import { describe, expect, it } from 'vitest';
import { ApiError, CancelledError } from '../../src/application/apiError';
import type { HttpRequest } from '../../src/infrastructure/httpClient';
import { hangingReply, headersOf, httpClient, json, noContent, problem, type FakeClientOptions, type Reply } from '../doubles';
import { CORRELATION_ID } from '../fixtures';

const GET: HttpRequest = { method: 'GET', path: '/api/x' };

/** Envía la petición dejando pasar los timeouts y las pausas, y devuelve el resultado o el error. */
async function outcome(replies: Reply[], request: HttpRequest = GET, options?: FakeClientOptions) {
  const client = httpClient(replies, options);
  const settled = client.http.send(request).catch((error: unknown) => error);
  await client.time.advance(60_000);
  return { ...client, result: await settled };
}

describe('what is sent', () => {
  it('the token, the correlationId, the Idempotency-Key and the body as JSON', async () => {
    const { calls } = await outcome([json(200, {})], { method: 'POST', path: '/api/x', body: { a: 1 }, idempotencyKey: 'key-1' });

    expect(calls[0].init.method).toBe('POST');
    expect(calls[0].init.body).toBe('{"a":1}');
    expect(calls[0].init.cache).toBe('no-store');
    expect(headersOf(calls[0])).toEqual({
      Accept: 'application/json',
      Authorization: 'Bearer the-token',
      'X-Correlation-Id': CORRELATION_ID,
      'Idempotency-Key': 'key-1',
      'Content-Type': 'application/json',
    });
  });

  it('only the query values that exist, with the lists separated by commas', async () => {
    const query = { zoneId: 'tafira', status: ['ACTIVE', 'FINISHED'], limit: 20, cursor: undefined, type: '', none: [] };

    const { calls } = await outcome([json(200, {})], { ...GET, query });

    expect(calls[0].url).toBe('/api/x?zoneId=tafira&status=ACTIVE%2CFINISHED&limit=20');
  });

  it('no Authorization and no Content-Type when they do not apply', async () => {
    const anonymous = await outcome([json(200, {})], { ...GET, anonymous: true });
    const signedOut = await outcome([json(200, {})], GET, { token: null });

    for (const { calls } of [anonymous, signedOut]) {
      expect(Object.keys(headersOf(calls[0])).sort()).toEqual(['Accept', 'X-Correlation-Id']);
    }
  });
});

describe('what comes back', () => {
  it('a 204 has no body', async () => {
    const { result, calls } = await outcome([noContent()], { method: 'DELETE', path: '/api/x' });

    expect(result).toBeUndefined();
    expect(calls).toHaveLength(1);
  });

  it('a problem+json becomes an ApiError with its data and the correlationId of the service', async () => {
    const correlationId = '11111111-1111-4111-8111-111111111111';
    const { result, calls } = await outcome([problem(409, 'active-ride-exists', { existingRideId: 'ride-1', correlationId })]);

    expect(result).toBeInstanceOf(ApiError);
    expect(result).toMatchObject({ status: 409, problem: { kind: 'active-ride-exists', existingRideId: 'ride-1' }, correlationId });
    expect(calls).toHaveLength(1);
  });

  it('an error without JSON does not break anything and keeps the correlationId of the header, or the one sent', async () => {
    const html = (headers: Record<string, string>) => new Response('<html>Bad request</html>', { status: 400, headers });

    const withHeader = await outcome([html({ 'X-Correlation-Id': 'from-header' })]);
    const without = await outcome([html({})]);
    const notAnObject = await outcome([json(400, 'oops')]);

    expect(withHeader.result).toMatchObject({ status: 400, problem: { kind: 'validation' }, correlationId: 'from-header' });
    expect(without.result).toMatchObject({ status: 400, correlationId: CORRELATION_ID });
    expect(notAnObject.result).toMatchObject({ status: 400, correlationId: CORRELATION_ID });
  });

  it('a 401 rejects the token it was sent with, unless the problem is the password', async () => {
    const expired = await outcome([problem(401, 'unauthorized')]);
    const wrongPassword = await outcome([problem(401, 'invalid-credentials')]);

    expect(expired.rejectedTokens).toEqual(['the-token']);
    expect(expired.result).toMatchObject({ status: 401, closedSession: true });
    expect(wrongPassword.rejectedTokens).toEqual([]);
    expect(wrongPassword.result).toMatchObject({ status: 401, closedSession: false });
  });

  it('a 401 to an anonymous request closes no session, so it is an error to show', async () => {
    const { result, rejectedTokens } = await outcome([problem(401, 'unauthorized')], { ...GET, anonymous: true });

    expect(rejectedTokens).toEqual([]);
    expect(result).toMatchObject({ status: 401, closedSession: false });
  });

  it('a 401 that arrives when its session is already over is a cancellation', async () => {
    const { http, session } = httpClient([() => ((session.current = 'another-token'), problem(401, 'unauthorized'))]);

    await expect(http.send(GET)).rejects.toThrow(CancelledError);
  });

  it('every response, also an error, sets the server time', async () => {
    const { http, clock } = httpClient([problem(404, 'not-found', {}, { Date: 'Tue, 01 Dec 2026 12:00:00 GMT' })]);

    await expect(http.send(GET)).rejects.toThrow(ApiError);

    expect(clock.now()).toEqual(new Date('2026-12-01T12:00:00.500Z'));
  });
});

describe('retries', () => {
  const down = () => problem(503, 'dependency-unavailable');

  it.each(['GET', 'POST', 'DELETE'] as const)('%s is repeated after transient failures with growing pauses', async (method) => {
    const { http, calls, time } = httpClient([down(), new TypeError('Failed to fetch'), json(200, { done: true })]);

    const result = http.send({ method, path: '/api/x', idempotencyKey: 'key-1' });
    await time.advance(224);
    expect(calls).toHaveLength(1);
    await time.advance(1);
    expect(calls).toHaveLength(2);
    await time.advance(449);
    expect(calls).toHaveLength(2);
    await time.advance(1);

    await expect(result).resolves.toEqual({ done: true });
    expect(new Set(calls.map((call) => headersOf(call)['Idempotency-Key']))).toEqual(new Set(['key-1']));
    expect(new Set(calls.map((call) => headersOf(call)['X-Correlation-Id']))).toEqual(new Set([CORRELATION_ID]));
  });

  it('PATCH is never repeated by itself', async () => {
    const { result, calls } = await outcome([down()], { method: 'PATCH', path: '/api/x', body: { version: 1 } });

    expect(result).toMatchObject({ status: 503 });
    expect(calls).toHaveLength(1);
  });

  it('gives up after the third attempt, also with the HTML of a gateway timeout', async () => {
    const gatewayTimeout = () => new Response('<html>504</html>', { status: 504 });

    const { result, calls } = await outcome([gatewayTimeout(), gatewayTimeout(), gatewayTimeout()]);

    expect(result).toMatchObject({ status: 504, problem: { kind: 'dependency-unavailable' } });
    expect(calls).toHaveLength(3);
  });

  it.each([400, 403, 404, 409])('a %i is definitive', async (status) => {
    const { result, calls } = await outcome([problem(status, 'whatever')]);

    expect(result).toMatchObject({ status });
    expect(calls).toHaveLength(1);
  });

  it.each([
    [0, 150],
    [1, 300],
  ])('the pauses are spread at random between half and the whole of their limit (%d)', async (random, pause) => {
    const { http, calls, time } = httpClient([down(), json(200, 'ok')], { random });

    const result = http.send(GET);
    await time.advance(pause - 1);
    expect(calls).toHaveLength(1);
    await time.advance(1);

    await expect(result).resolves.toBe('ok');
  });

  const downFor = (retryAfter: string) => problem(503, 'dependency-unavailable', {}, { 'Retry-After': retryAfter });

  it.each([
    ['is respected', '2', 2000],
    ['is respected up to five seconds', '5', 5000],
    ['never shortens the normal pause', '0', 225],
    ['is ignored when it is a date', 'Tue, 01 Dec 2026 12:00:00 GMT', 225],
  ])('Retry-After %s', async (_name, retryAfter, pause) => {
    const { http, calls, time } = httpClient([downFor(retryAfter), json(200, 'ok')]);

    const result = http.send(GET);
    await time.advance(pause - 1);
    expect(calls).toHaveLength(1);
    await time.advance(1);

    await expect(result).resolves.toBe('ok');
  });

  it.each<[after: string, replies: Reply[], status: number, lostAttempt: boolean]>([
    ['an attempt without answer', [new TypeError('Failed to fetch'), problem(409, 'vehicle-not-available')], 409, true],
    ['an attempt that was cut', [hangingReply, problem(409, 'vehicle-not-available')], 409, true],
    ['one without answer and one refused', [hangingReply, problem(503, 'x'), problem(503, 'x')], 503, true],
    ['an attempt that was answered', [problem(503, 'x'), problem(409, 'vehicle-not-available')], 409, false],
    ['nothing', [problem(409, 'vehicle-not-available')], 409, false],
  ])('the error says if an attempt was lost, because it may have been applied: after %s', async (_, replies, status, lostAttempt) => {
    const { result } = await outcome(replies, { method: 'POST', path: '/api/x' });

    expect(result).toBeInstanceOf(ApiError);
    expect(result).toMatchObject({ status, correlationId: CORRELATION_ID, lostAttempt });
  });

  it('when Retry-After asks for more than five seconds the error is shown at once', async () => {
    const { http, calls, time } = httpClient([downFor('6')]);

    await expect(http.send(GET)).rejects.toMatchObject({ status: 503, retryAfterSeconds: 6 });
    expect(calls).toHaveLength(1);
    expect(time.pendingTasks()).toBe(0);
  });

  it.each([['another-token'], [null]])('is never signed with the token of another session (%s)', async (token) => {
    const { http, calls, time, session } = httpClient([down(), json(200, {})]);

    const result = expect(http.send({ method: 'POST', path: '/api/x', idempotencyKey: 'key-1' })).rejects.toThrow(CancelledError);
    await time.advance(100);
    session.current = token;
    await time.advance(60_000);

    await result;
    expect(calls).toHaveLength(1);
  });

  it.each([['another-token'], [null]])('its answer is not delivered to another session (%s)', async (token) => {
    const { http, session } = httpClient([() => ((session.current = token), json(200, { fullName: 'Laura' }))]);

    await expect(http.send(GET)).rejects.toThrow(CancelledError);
  });

  it('an anonymous request does not depend on the session', async () => {
    const { http, calls, time, session } = httpClient([down(), json(200, 'ok')]);

    const result = http.send({ ...GET, anonymous: true });
    await time.advance(100);
    session.current = 'another-token';
    await time.advance(1000);

    await expect(result).resolves.toBe('ok');
    expect(headersOf(calls[1]).Authorization).toBeUndefined();
  });
});

describe('timeout and cancellation', () => {
  it('an attempt that takes more than 3 seconds counts as a network failure and is repeated', async () => {
    const { http, calls, time } = httpClient([hangingReply, json(200, 'late but fine')]);

    const result = http.send(GET);
    await time.advance(2999);
    expect(calls[0].init.signal?.aborted).toBe(false);
    await time.advance(1);
    expect(calls[0].init.signal?.aborted).toBe(true);
    await time.advance(225);

    await expect(result).resolves.toBe('late but fine');
  });

  it('a timeout is an error to show', async () => {
    const { result } = await outcome([hangingReply, hangingReply, hangingReply]);

    expect(result).toMatchObject({ status: 0, problem: { kind: 'network' }, message: 'timeout' });
  });

  it('leaving the screen cancels the request in progress, and is not a timeout', async () => {
    const { http, calls, time } = httpClient([hangingReply]);
    const leaving = new AbortController();
    const result = http.send({ ...GET, signal: leaving.signal });

    leaving.abort();

    await expect(result).rejects.toThrow(CancelledError);
    expect(calls[0].init.signal?.aborted).toBe(true);
    expect(time.pendingTasks()).toBe(0);
  });

  it('leaving the screen also cancels the pause between attempts', async () => {
    const { http, calls, time } = httpClient([problem(503, 'dependency-unavailable'), json(200, {})]);
    const leaving = new AbortController();
    const result = http.send({ ...GET, signal: leaving.signal });
    const cancelled = expect(result).rejects.toThrow(CancelledError);
    await time.advance(100);

    leaving.abort();

    await cancelled;
    await time.advance(60_000);
    expect(calls).toHaveLength(1);
    expect(time.pendingTasks()).toBe(0);
  });

  it('sends nothing if the screen had already been left', async () => {
    const { http, calls } = httpClient([]);

    await expect(http.send({ ...GET, signal: AbortSignal.abort() })).rejects.toThrow(CancelledError);
    expect(calls).toHaveLength(0);
  });
});
