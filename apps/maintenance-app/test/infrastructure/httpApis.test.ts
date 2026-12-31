/** Login contra identity con un fetch falso: la petición del contrato, sus reintentos y las respuestas sin token. */
import { describe, expect, it } from 'vitest';
import { HttpAuthenticator } from '../../src/infrastructure/httpApis';
import { HttpClient } from '../../src/infrastructure/httpClient';
import { fakeFetch, json } from '../fixtures';

const CREDENTIALS = { email: 'tech@example.com', password: 'only-for-tests' };

function authenticator(responses: Array<Response | Error>) {
  const { fetch, calls } = fakeFetch(responses);
  const http = new HttpClient(fetch, () => null, () => 'corr-1', undefined, async () => undefined);
  return { identity: new HttpAuthenticator(http), calls };
}

describe('http authenticator', () => {
  it('posts only the credentials in the body, without Authorization or Idempotency-Key', async () => {
    const { identity, calls } = authenticator([json(200, { accessToken: 'a.b.c', tokenType: 'Bearer', expiresIn: 28800 })]);

    expect(await identity.logIn(CREDENTIALS)).toBe('a.b.c');

    expect(calls).toHaveLength(1);
    expect(calls[0].url).toBe('/api/identity/auth/login');
    expect(calls[0].init.method).toBe('POST');
    expect(JSON.parse(String(calls[0].init.body))).toEqual(CREDENTIALS);
    expect(calls[0].init.headers).toEqual({
      Accept: 'application/json',
      'Content-Type': 'application/json',
      'X-Correlation-Id': 'corr-1',
    });
  });

  it('retries a 503', async () => {
    const { identity, calls } = authenticator([json(503, {}), json(200, { accessToken: 'a.b.c' })]);

    expect(await identity.logIn(CREDENTIALS)).toBe('a.b.c');
    expect(calls).toHaveLength(2);
  });

  it('gives up after three attempts, keeping the correlationId', async () => {
    const { identity, calls } = authenticator([json(503, {}), new TypeError('Failed to fetch'), json(503, {}), json(200, {})]);

    await expect(identity.logIn(CREDENTIALS)).rejects.toMatchObject({ status: 503, correlationId: 'corr-1' });
    expect(calls).toHaveLength(3);
  });

  it('does not retry a 401', async () => {
    const { identity, calls } = authenticator([json(401, { type: '/problems/invalid-credentials' }), json(200, { accessToken: 'a.b.c' })]);

    await expect(identity.logIn(CREDENTIALS)).rejects.toMatchObject({ status: 401, type: '/problems/invalid-credentials' });
    expect(calls).toHaveLength(1);
  });

  it.each([
    ['a null body', null],
    ['a text body', 'a.b.c'],
    ['no token', { tokenType: 'Bearer' }],
    ['a numeric token', { accessToken: 42 }],
  ])('rejects a 200 with %s', async (_name, body) => {
    const { identity } = authenticator([json(200, body)]);

    await expect(identity.logIn(CREDENTIALS)).rejects.toThrow('The login response has no access token');
  });
});
