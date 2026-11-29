/** Sesión del técnico a partir del JWT (HS256, claims sub y roles): solo se lee, la firma la valida cada servicio. */
export interface Session {
  token: string;
  technicianId: string;
  roles: string[];
  expiresAt: Date | null;
}

export class InvalidSessionError extends Error {}

export const REQUIRED_ROLE = 'maintenance';

export function sessionFromToken(rawToken: string, now: Date): Session {
  const token = rawToken.trim().replace(/^Bearer\s+/i, '');
  const parts = token.split('.');
  if (parts.length !== 3) {
    throw new InvalidSessionError('El token no tiene formato JWT');
  }
  const claims = decodeClaims(parts[1]);
  const technicianId = typeof claims.sub === 'string' ? claims.sub : '';
  const roles = Array.isArray(claims.roles) ? claims.roles.filter((r): r is string => typeof r === 'string') : [];
  const expiresAt = typeof claims.exp === 'number' ? new Date(claims.exp * 1000) : null;
  if (!technicianId) {
    throw new InvalidSessionError('El token no tiene usuario (sub)');
  }
  if (!roles.includes(REQUIRED_ROLE)) {
    throw new InvalidSessionError(`El token no tiene el rol ${REQUIRED_ROLE}`);
  }
  if (expiresAt && expiresAt.getTime() <= now.getTime()) {
    throw new InvalidSessionError('El token ha caducado');
  }
  return { token, technicianId, roles, expiresAt };
}

export function isExpired(session: Session, now: Date): boolean {
  return session.expiresAt !== null && session.expiresAt.getTime() <= now.getTime();
}

function decodeClaims(segment: string): Record<string, unknown> {
  try {
    const base64 = segment.replace(/-/g, '+').replace(/_/g, '/').padEnd(Math.ceil(segment.length / 4) * 4, '=');
    const json = new TextDecoder().decode(Uint8Array.from(atob(base64), (c) => c.charCodeAt(0)));
    const claims: unknown = JSON.parse(json);
    if (typeof claims !== 'object' || claims === null) {
      throw new Error('not an object');
    }
    return claims as Record<string, unknown>;
  } catch {
    throw new InvalidSessionError('No se pueden leer los datos del token');
  }
}
