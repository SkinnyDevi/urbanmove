/** Entrar y registrarse: el alta y la entrada son dos pasos, y si solo sale bien el primero la cuenta ya existe. */
import type { Credentials, Registration } from '../domain/account';
import { InvalidSessionError } from '../domain/session';
import { ApiError, CancelledError } from './apiError';
import type { IdempotentActions } from './idempotentActions';
import type { Authenticator, Registrar } from './ports/accountPorts';
import type { RequestOptions } from './ports/devicePorts';
import type { SessionManager } from './sessionManager';

export type LogInResult =
  | { kind: 'signed-in' }
  /** Credenciales erróneas, o una cuenta que no sirve para esta app. */
  | { kind: 'refused'; reason: ApiError | InvalidSessionError };

export type SignUpResult =
  | { kind: 'signed-in' }
  | { kind: 'email-taken'; reason: ApiError }
  /** La cuenta está creada, pero no se ha podido entrar: registrarse otra vez daría email-already-registered. */
  | { kind: 'account-only'; reason: unknown };

export interface AccessDependencies {
  accounts: Authenticator & Registrar;
  actions: IdempotentActions;
  session: Pick<SessionManager, 'open'>;
}

export class AccessWorkflow {
  constructor(private readonly deps: AccessDependencies) {}

  async logIn(credentials: Credentials, options: RequestOptions = {}): Promise<LogInResult> {
    try {
      await this.enter(credentials, options);
      return { kind: 'signed-in' };
    } catch (error) {
      if (error instanceof InvalidSessionError || isProblem(error, 'invalid-credentials')) {
        return { kind: 'refused', reason: error };
      }
      throw error;
    }
  }

  async signUp(registration: Registration, options: RequestOptions = {}): Promise<SignUpResult> {
    const { accounts, actions } = this.deps;
    try {
      await actions.run({ name: 'register', data: registration }, (key) => accounts.register(registration, key, options));
    } catch (error) {
      if (isProblem(error, 'email-already-registered')) {
        return { kind: 'email-taken', reason: error };
      }
      throw error;
    }
    try {
      await this.enter({ email: registration.email, password: registration.password }, options);
      return { kind: 'signed-in' };
    } catch (error) {
      if (error instanceof CancelledError) {
        throw error;
      }
      return { kind: 'account-only', reason: error };
    }
  }

  private async enter(credentials: Credentials, options: RequestOptions): Promise<void> {
    const { accessToken } = await this.deps.accounts.logIn(credentials, options);
    this.deps.session.open(accessToken);
  }
}

function isProblem(error: unknown, kind: ApiError['problem']['kind']): error is ApiError {
  return error instanceof ApiError && error.problem.kind === kind;
}
