/** Sesión de la persona usuaria a partir del JWT de identity: solo se lee, la firma la valida cada servicio. */
export interface Session {
  token: string;
  userId: string;
  roles: readonly string[];
  expiresAt: Date | null;
}

export class InvalidSessionError extends Error {}

export const REQUIRED_ROLE = 'user';
const USER_ID = /^usr-[a-z0-9-]+$/;

/** Se le enseñan a la persona: qué falla en el token no le ayuda. */
const CANNOT_OPEN = 'No se ha podido abrir la sesión. Vuelve a entrar.';
const CANNOT_USE = 'Esta cuenta no puede usar la app de usuario.';

/** No mira la caducidad: eso depende de la hora y lo decide quien llama con isExpired. */
export function sessionFromToken(token: string): Session {
  const parts = token.split('.');
  if (parts.length !== 3) {
    throw new InvalidSessionError(CANNOT_OPEN);
  }
  const claims = decodeClaims(parts[1]);
  if (typeof claims.sub !== 'string' || !USER_ID.test(claims.sub)) {
    throw new InvalidSessionError(CANNOT_USE);
  }
  const roles = Array.isArray(claims.roles) ? claims.roles.filter((r): r is string => typeof r === 'string') : [];
  if (!roles.includes(REQUIRED_ROLE)) {
    throw new InvalidSessionError(CANNOT_USE);
  }
  const expiresAt = typeof claims.exp === 'number' ? new Date(claims.exp * 1000) : null;
  return { token, userId: claims.sub, roles, expiresAt };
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
    throw new InvalidSessionError(CANNOT_OPEN);
  }
}
