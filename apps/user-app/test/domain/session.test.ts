/** La sesión solo se lee de un JWT con formato válido, de una persona (usr-…) y con el rol user. */
import { describe, expect, it } from 'vitest';
import { InvalidSessionError, isExpired, sessionFromToken } from '../../src/domain/session';
import { jwt, NOW } from '../fixtures';

const IN_AN_HOUR = NOW.getTime() / 1000 + 3600;

const CANNOT_OPEN = 'No se ha podido abrir la sesión. Vuelve a entrar.';
const CANNOT_USE = 'Esta cuenta no puede usar la app de usuario.';

describe('session from token', () => {
  it('reads the user, the roles and the expiry date', () => {
    const token = jwt({ sub: 'usr-0007', roles: ['user', 'admin'], exp: IN_AN_HOUR });

    expect(sessionFromToken(token)).toEqual({
      token,
      userId: 'usr-0007',
      roles: ['user', 'admin'],
      expiresAt: new Date('2026-12-01T10:00:00.000Z'),
    });
  });

  it.each([
    ['without three parts', 'abc', CANNOT_OPEN],
    ['with unreadable claims', 'a.@@@.c', CANNOT_OPEN],
    ['whose claims are not an object', `a.${btoa('42')}.c`, CANNOT_OPEN],
    ['without a user', jwt({ sub: undefined }), CANNOT_USE],
    ['of a service', jwt({ sub: 'svc-incidents' }), CANNOT_USE],
    ['without the user role', jwt({ roles: ['maintenance'] }), CANNOT_USE],
    ['whose roles are not a list', jwt({ roles: 'user' }), CANNOT_USE],
  ])('rejects a token %s', (_name, token, message) => {
    expect(() => sessionFromToken(token)).toThrow(InvalidSessionError);
    expect(() => sessionFromToken(token)).toThrow(message);
  });

  it('is evaluated against the time it is given, and expires exactly at exp', () => {
    const session = sessionFromToken(jwt({ exp: IN_AN_HOUR }));

    expect(isExpired(session, NOW)).toBe(false);
    expect(isExpired(session, new Date(IN_AN_HOUR * 1000 - 1))).toBe(false);
    expect(isExpired(session, new Date(IN_AN_HOUR * 1000))).toBe(true);
  });

  it('never expires when the token has no exp', () => {
    expect(isExpired(sessionFromToken(jwt({ exp: undefined })), new Date('2100-01-01T00:00:00.000Z'))).toBe(false);
  });
});
