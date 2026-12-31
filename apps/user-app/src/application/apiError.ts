/** Errores que cruzan la app: respuesta de un servicio, operación cancelada y aviso propio; y qué se enseña de cada uno. */
import { InvalidSessionError } from '../domain/session';
import { problemMessage, type Problem } from './problem';

export interface ApiFailure {
  /** 0 si no hubo respuesta. */
  status: number;
  problem: Problem;
  correlationId: string;
  /** Texto técnico en inglés, solo para diagnóstico. */
  detail?: string;
  retryAfterSeconds?: number;
  /** true si por este 401 se ha cerrado la sesión, que ya tiene su propio aviso. */
  closedSession?: boolean;
  /** true si un intento anterior de la misma petición se quedó sin respuesta: el servicio pudo aplicarlo. */
  lostAttempt?: boolean;
}

export class ApiError extends Error {
  readonly status: number;
  readonly problem: Problem;
  readonly correlationId: string;
  readonly retryAfterSeconds: number | undefined;
  readonly closedSession: boolean;
  readonly lostAttempt: boolean;

  constructor(private readonly failure: ApiFailure) {
    super(failure.detail ?? `${failure.problem.kind} (HTTP ${failure.status})`);
    this.status = failure.status;
    this.problem = failure.problem;
    this.correlationId = failure.correlationId;
    this.retryAfterSeconds = failure.retryAfterSeconds;
    this.closedSession = failure.closedSession ?? false;
    this.lostAttempt = failure.lostAttempt ?? false;
  }

  static network(correlationId: string, detail: string): ApiError {
    return new ApiError({ status: 0, problem: { kind: 'network' }, correlationId, detail });
  }

  afterLostAttempt(): ApiError {
    return new ApiError({ ...this.failure, lostAttempt: true });
  }

  /** No se sabe si la operación llegó a aplicarse, o puede ir bien si se repite. */
  isTransient(): boolean {
    return this.status === 0 || this.status === 408 || this.status === 429 || this.status >= 500;
  }

  userMessage(): string {
    return problemMessage(this.problem);
  }
}

/** La operación pudo aplicarse, aunque no se sepa: no hubo respuesta clara o chocó con otra a la vez, quizá con ella misma. */
export function isDoubtful(error: unknown): error is ApiError {
  return error instanceof ApiError && (error.isTransient() || error.problem.kind === 'concurrent-update');
}

/** La persona salió de la pantalla o la sesión con la que se pidió ya no es la actual: no es un fallo y no se enseña. */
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
  /** No es un fallo previsto sino de programación: además de enseñarlo, tiene que llegar a la consola. */
  unexpected?: boolean;
}

/** Qué enseñar de un error, o null si no hay nada que decir (cancelación, o sesión cerrada, que ya tiene su aviso). */
export function errorNotice(error: unknown): ErrorNotice | null {
  if (error instanceof CancelledError || (error instanceof ApiError && error.closedSession)) {
    return null;
  }
  if (error instanceof ApiError) {
    return { message: error.userMessage(), correlationId: error.correlationId };
  }
  if (error instanceof UserFacingError || error instanceof InvalidSessionError) {
    return { message: error.message };
  }
  return { message: 'Ha ocurrido un error inesperado.', unexpected: true };
}
