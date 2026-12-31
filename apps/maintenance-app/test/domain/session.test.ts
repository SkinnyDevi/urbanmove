/** La sesión solo se abre con un JWT legible, con usuario, con rol maintenance y sin caducar. */
import { describe, expect, it } from 'vitest';
import { InvalidSessionError, isExpired, sessionFromToken } from '../../src/domain/session';
import { jwt } from '../fixtures';

const now = new Date('2026-11-29T10:00:00.000Z');
const inAnHour = now.getTime() / 1000 + 3600;

describe('session from token', () => {
  it('reads the technician and roles', () => {
    const session = sessionFromToken(jwt({ sub: 'usr-tecnico-01', roles: ['maintenance'], exp: inAnHour }), now);

    expect(session.technicianId).toBe('usr-tecnico-01');
    expect(session.roles).toEqual(['maintenance']);
    expect(session.expiresAt?.toISOString()).toBe('2026-11-29T11:00:00.000Z');
  });

  it('accepts a pasted "Bearer ..." with spaces', () => {
    const token = jwt({ sub: 'usr-tecnico-01', roles: ['maintenance'] });

    expect(sessionFromToken(`  Bearer ${token}\n`, now).token).toBe(token);
  });

  it.each([
    ['not a jwt', 'abc', 'unreadable', /formato válido/],
    ['unreadable claims', 'a.@@@.c', 'unreadable', /No se pueden leer/],
    ['no user', jwt({ roles: ['maintenance'] }), 'unreadable', /quién es el técnico/],
    ['wrong role', jwt({ sub: 'usr-1', roles: ['user'] }), 'no-access', /no tiene acceso a mantenimiento/],
    ['only the admin role', jwt({ sub: 'usr-1', roles: ['admin'] }), 'no-access', /no tiene acceso a mantenimiento/],
    ['expired', jwt({ sub: 'usr-1', roles: ['maintenance'], exp: now.getTime() / 1000 - 1 }), 'expired', /caducado/],
  ])('rejects a token with %s', (_name, token, reason, message) => {
    expect(() => sessionFromToken(token, now)).toThrow(InvalidSessionError);
    expect(() => sessionFromToken(token, now)).toThrow(message);
    expect(() => sessionFromToken(token, now)).toThrow(expect.objectContaining({ reason }));
  });

  it('knows when it expires', () => {
    const session = sessionFromToken(jwt({ sub: 'usr-1', roles: ['maintenance'], exp: inAnHour }), now);

    expect(isExpired(session, now)).toBe(false);
    expect(isExpired(session, new Date(inAnHour * 1000))).toBe(true);
  });
});
