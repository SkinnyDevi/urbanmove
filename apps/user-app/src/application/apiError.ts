/** Errores que cruzan la app: respuesta de un servicio, operación cancelada y aviso propio; y qué se enseña de cada uno. */
import { InvalidSessionError } from '../domain/session';
import { problemMessage, type Problem } from './problem';

interface ApiFailure {
  /** 0 si no hubo respuesta. */
  status: number;
  problem: Problem;
  correlationId: string;
  /** Texto técnico en inglés, solo para diagnóstico. */
  detail?: string;
  retryAfterSeconds?: number;
}

export class ApiError extends Error {
  readonly status: number;
  readonly problem: Problem;
  readonly correlationId: string;
  readonly retryAfterSeconds: number | undefined;

  constructor(failure: ApiFailure) {
    super(failure.detail ?? `${failure.problem.kind} (HTTP ${failure.status})`);
    this.status = failure.status;
    this.problem = failure.problem;
    this.correlationId = failure.correlationId;
    this.retryAfterSeconds = failure.retryAfterSeconds;
  }

  static network(correlationId: string, detail: string): ApiError {
    return new ApiError({ status: 0, problem: { kind: 'network' }, correlationId, detail });
  }

  /** No se sabe si la operación llegó a aplicarse, o puede ir bien si se repite. */
  isTransient(): boolean {
    return this.status === 0 || this.status === 408 || this.status === 429 || this.status >= 500;
  }

  /** Equivocarse de contraseña también es un 401, pero no significa que la sesión haya dejado de valer. */
  closesSession(): boolean {
    return this.status === 401 && this.problem.kind !== 'invalid-credentials';
  }

  userMessage(): string {
    return problemMessage(this.problem);
  }
}

/** La persona salió de la pantalla o cerró la sesión: no es un fallo y no se enseña. */
export class CancelledError extends Error {
  constructor() {
    super('cancelled');
  }
}

/** Aviso propio de la app, escrito en español para enseñarlo tal cual. */
export class UserFacingError extends Error {}

export interface ErrorNotice {
  message: string;
  correlationId?: string;
}

/** Qué enseñar de un error, o null si no hay nada que decir (cancelación, o sesión cerrada, que ya tiene su aviso). */
export function errorNotice(error: unknown): ErrorNotice | null {
  if (error instanceof CancelledError || (error instanceof ApiError && error.closesSession())) {
    return null;
  }
  if (error instanceof ApiError) {
    return { message: error.userMessage(), correlationId: error.correlationId };
  }
  if (error instanceof UserFacingError || error instanceof InvalidSessionError) {
    return { message: error.message };
  }
  return { message: 'Ha ocurrido un error inesperado.' };
}
