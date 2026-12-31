/** Caso de uso: entrar con correo y contraseña. Todo intento, también uno que falla sin preverlo, acaba en un LoginResult. */
import { InvalidSessionError, sessionFromToken, type Session } from '../domain/session';
import { ApiError } from './apiError';
import type { Authenticator, Credentials } from './ports';

export type LoginResult =
  | { kind: 'signed-in'; session: Session }
  | { kind: 'refused'; reason: 'invalid-credentials' | 'no-access' }
  | { kind: 'failed'; reason: 'invalid-request' | 'unavailable'; correlationId?: string };

export class LoginWorkflow {
  constructor(
    private readonly authenticator: Authenticator,
    private readonly now: () => Date,
  ) {}

  async logIn(credentials: Credentials): Promise<LoginResult> {
    try {
      const token = await this.authenticator.logIn(credentials);
      return { kind: 'signed-in', session: sessionFromToken(token, this.now()) };
    } catch (error) {
      return resultOf(error);
    }
  }
}

function resultOf(error: unknown): LoginResult {
  if (error instanceof InvalidSessionError && error.reason === 'no-access') {
    return { kind: 'refused', reason: 'no-access' };
  }
  if (!(error instanceof ApiError)) {
    return { kind: 'failed', reason: 'unavailable' };
  }
  if (error.isUnauthorized() && error.type === '/problems/invalid-credentials') {
    return { kind: 'refused', reason: 'invalid-credentials' };
  }
  return { kind: 'failed', reason: error.status === 400 ? 'invalid-request' : 'unavailable', correlationId: error.correlationId };
}
