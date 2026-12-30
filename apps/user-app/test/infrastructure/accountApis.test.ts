/** Adaptadores de la cuenta: qué se cancela al salir, qué se reintenta y qué 401 cierra la sesión. */
import { describe, expect, it } from 'vitest';
import { CancelledError } from '../../src/application/apiError';
import type { RequestOptions } from '../../src/application/ports/devicePorts';
import { HttpAccounts, HttpProfiles } from '../../src/infrastructure/accountApis';
import type { HttpClient } from '../../src/infrastructure/httpClient';
import { hangingReply, httpClient, noContent, problem } from '../doubles';

const CREDENTIALS = { email: 'laura@example.com', password: 'secret-password' };

type Use = (http: HttpClient, options?: RequestOptions) => Promise<unknown>;

const logIn: Use = (http, options) => new HttpAccounts(http).logIn(CREDENTIALS, options);
const update: Use = (http, options) => new HttpProfiles(http).update({ version: 1, phone: null }, options);
const close: Use = (http, options) => new HttpAccounts(http).closeMine(options);

describe('account adapters', () => {
  it.each<[string, Use]>([
    ['log in', logIn],
    ['register', (http, options) => new HttpAccounts(http).register({ ...CREDENTIALS, fullName: 'Laura' }, 'key', options)],
    ['close account', close],
    ['admins', (http, options) => new HttpAccounts(http).activeAdmins(undefined, options)],
    ['profile', (http, options) => new HttpProfiles(http).mine(options)],
    ['update profile', update],
    ['erase profile', (http, options) => new HttpProfiles(http).eraseMine(options)],
  ])('%s: the request is cancelled when the user leaves the screen', async (_name, use) => {
    const { http, calls } = httpClient([hangingReply]);
    const leaving = new AbortController();
    const result = use(http, { signal: leaving.signal });

    leaving.abort();

    await expect(result).rejects.toThrow(CancelledError);
    expect(calls[0].init.signal?.aborted).toBe(true);
  });

  it('a wrong password does not reject the open session, but any other 401 does', async () => {
    const { http, rejectedTokens } = httpClient([problem(401, 'invalid-credentials'), problem(401, 'unauthorized')]);

    await expect(logIn(http)).rejects.toMatchObject({ problem: { kind: 'invalid-credentials' }, closedSession: false });
    expect(rejectedTokens).toEqual([]);
    await expect(close(http)).rejects.toMatchObject({ closedSession: true });

    expect(rejectedTokens).toEqual(['the-token']);
  });

  it('an update is sent only once, while a closure is repeated until it answers', async () => {
    const updating = httpClient([problem(504, 'x')]);
    await expect(update(updating.http)).rejects.toThrow();
    expect(updating.calls).toHaveLength(1);

    const closing = httpClient([problem(504, 'x'), noContent()]);
    const closed = close(closing.http);
    await closing.time.advance(1000);
    await closed;

    expect(closing.calls).toHaveLength(2);
  });
});
