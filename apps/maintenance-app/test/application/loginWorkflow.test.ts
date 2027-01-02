/** Entrar con un autenticador falso: cada respuesta de identity, también las imprevistas, acaba en un resultado. */
import { describe, expect, it } from 'vitest';
import { ApiError } from '../../src/application/apiError';
import { LoginWorkflow, type LoginResult } from '../../src/application/loginWorkflow';
import type { Credentials } from '../../src/application/ports';
import { jwt } from '../fixtures';

const NOW = new Date('2026-11-29T10:00:00.000Z');
const EXP = NOW.getTime() / 1000 + 28_800;
const CREDENTIALS: Credentials = { email: 'tech@example.com', password: 'only-for-tests' };

function logInWith(answer: () => string): Promise<LoginResult> {
  return new LoginWorkflow({ logIn: async () => answer() }, () => NOW).logIn(CREDENTIALS);
}

function rejecting(status: number, type: string): () => never {
  return () => {
    throw new ApiError(status, type, 'Title', 'Detail', 'corr-1');
  };
}

describe('login workflow', () => {
  it('sends the credentials as typed and opens the session of a technician', async () => {
    const sent: Credentials[] = [];
    const token = jwt({ sub: 'usr-0002', roles: ['maintenance'], exp: EXP });
    const authenticator = { logIn: async (credentials: Credentials) => { sent.push(credentials); return token; } };

    const result = await new LoginWorkflow(authenticator, () => NOW).logIn({ email: 'tech@example.com', password: ' with spaces ' });

    expect(sent).toEqual([{ email: 'tech@example.com', password: ' with spaces ' }]);
    expect(result).toEqual({
      kind: 'signed-in',
      session: { token, technicianId: 'usr-0002', roles: ['maintenance'], expiresAt: new Date(EXP * 1000) },
    });
  });

  it('refuses wrong credentials', async () => {
    expect(await logInWith(rejecting(401, '/problems/invalid-credentials'))).toEqual({ kind: 'refused', reason: 'invalid-credentials' });
  });

  it.each([['user'], ['admin']])('refuses an account that only has the role %s', async (role) => {
    expect(await logInWith(() => jwt({ sub: 'usr-0007', roles: [role], exp: EXP }))).toEqual({ kind: 'refused', reason: 'no-access' });
  });

  it('reports a 400 as an invalid request with its correlationId', async () => {
    expect(await logInWith(rejecting(400, '/problems/validation-error')))
      .toEqual({ kind: 'failed', reason: 'invalid-request', correlationId: 'corr-1' });
  });

  it.each([
    ['a network failure or timeout', 0, '/problems/network'],
    ['a 503', 503, 'about:blank'],
    ['a 403', 403, '/problems/forbidden'],
    ['a 404', 404, '/problems/not-found'],
    ['a 405', 405, 'about:blank'],
    ['a 401 of another type', 401, '/problems/unauthorized'],
    ['the credentials type with another status', 403, '/problems/invalid-credentials'],
  ])('reports %s as unavailable with its correlationId', async (_name, status, type) => {
    expect(await logInWith(rejecting(status, type))).toEqual({ kind: 'failed', reason: 'unavailable', correlationId: 'corr-1' });
  });

  it.each([
    ['unreadable', 'not-a-jwt'],
    ['without a user', jwt({ roles: ['maintenance'], exp: EXP })],
    ['already expired', jwt({ sub: 'usr-0002', roles: ['maintenance'], exp: NOW.getTime() / 1000 })],
  ])('does not open a session with a token that is %s', async (_name, token) => {
    expect(await logInWith(() => token)).toEqual({ kind: 'failed', reason: 'unavailable' });
  });

  it('answers after an unexpected error too, without leaking its text', async () => {
    const result = await logInWith(() => { throw new TypeError(`cannot send ${CREDENTIALS.password}`); });

    expect(result).toEqual({ kind: 'failed', reason: 'unavailable' });
  });
});
