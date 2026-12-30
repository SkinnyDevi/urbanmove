/** Cliente HTTP: JWT, X-Correlation-Id, timeout de 3 s y reintentos con backoff exponencial y jitter (AGENTS.md 6). */
import { ApiError, CancelledError } from '../application/apiError';
import type { NewId, RequestOptions, Scheduler } from '../application/ports/devicePorts';
import { problemFrom } from '../application/problem';
import { sleep } from '../application/waiting';
import type { ServerClock } from './serverClock';

export interface HttpRequest extends RequestOptions {
  method: 'GET' | 'POST' | 'PATCH' | 'DELETE';
  /** `/api/<servicio>/<ruta del contrato>`. */
  path: string;
  /** Una lista se envía separada por comas; undefined, el texto vacío y la lista vacía no se envían. */
  query?: Record<string, string | number | readonly string[] | undefined>;
  body?: unknown;
  idempotencyKey?: string;
  /** Endpoint público (entrar y registrarse): no se envía Authorization. */
  anonymous?: boolean;
}

export interface HttpOptions {
  timeoutMs: number;
  attempts: number;
  baseDelayMs: number;
  /** Tope de Retry-After: más que esto, la persona prefiere ver el error y decidir. */
  maxRetryAfterMs: number;
}

export type FetchFn = (url: string, init: RequestInit) => Promise<Response>;

/** Sesión con la que se firman las peticiones. */
export interface TokenHolder {
  token(): string | null;
  /** El servicio ha respondido 401 a una petición firmada con este token. */
  reject(token: string): void;
}

export interface HttpDependencies {
  fetchFn: FetchFn;
  session: TokenHolder;
  clock: ServerClock;
  scheduler: Scheduler;
  newId: NewId;
  /** Entre 0 y 1, para repartir los reintentos. */
  random: () => number;
  options?: HttpOptions;
}

export const DEFAULT_OPTIONS: HttpOptions = { timeoutMs: 3000, attempts: 3, baseDelayMs: 300, maxRetryAfterMs: 5000 };

export class HttpClient {
  private readonly options: HttpOptions;

  constructor(private readonly deps: HttpDependencies) {
    this.options = deps.options ?? DEFAULT_OPTIONS;
  }

  async send<T>(request: HttpRequest): Promise<T> {
    const correlationId = this.deps.newId();
    const attempts = request.method === 'PATCH' ? 1 : this.options.attempts;
    for (let attempt = 1; ; attempt++) {
      try {
        return await this.once<T>(request, correlationId);
      } catch (error) {
        if (!(error instanceof ApiError) || !error.isTransient() || attempt >= attempts) {
          throw error;
        }
        await sleep(this.deps.scheduler, this.pauseAfter(attempt, error), request.signal);
      }
    }
  }

  private async once<T>(request: HttpRequest, correlationId: string): Promise<T> {
    const token = request.anonymous ? null : this.deps.session.token();
    const controller = new AbortController();
    const abort = () => controller.abort();
    if (request.signal?.aborted) {
      throw new CancelledError();
    }
    request.signal?.addEventListener('abort', abort, { once: true });
    const cancelTimeout = this.deps.scheduler.after(this.options.timeoutMs, abort);
    try {
      const response = await this.exchange(request, headersOf(request, token, correlationId), controller.signal);
      return await this.read<T>(response, token, correlationId);
    } catch (error) {
      if (request.signal?.aborted) {
        throw new CancelledError();
      }
      throw error instanceof ApiError
        ? error
        : ApiError.network(correlationId, controller.signal.aborted ? 'timeout' : String(error));
    } finally {
      cancelTimeout();
      request.signal?.removeEventListener('abort', abort);
    }
  }

  private async exchange(request: HttpRequest, headers: Record<string, string>, signal: AbortSignal): Promise<Response> {
    const { clock, fetchFn } = this.deps;
    const sentAt = clock.localNow();
    const response = await fetchFn(urlOf(request), {
      method: request.method,
      headers,
      body: request.body === undefined ? undefined : JSON.stringify(request.body),
      // Son datos personales y, además, una respuesta guardada traería una fecha antigua.
      cache: 'no-store',
      signal,
    });
    clock.observe(response.headers.get('Date'), sentAt, clock.localNow());
    return response;
  }

  private async read<T>(response: Response, token: string | null, correlationId: string): Promise<T> {
    if (response.ok) {
      return (response.status === 204 ? undefined : await response.json()) as T;
    }
    const error = await errorOf(response, correlationId);
    if (token !== null && error.closesSession()) {
      this.deps.session.reject(token);
    }
    throw error;
  }

  private pauseAfter(attempt: number, error: ApiError): number {
    const ceiling = this.options.baseDelayMs * 2 ** (attempt - 1);
    const backoff = Math.round(ceiling / 2 + this.deps.random() * (ceiling / 2));
    return Math.max(backoff, Math.min((error.retryAfterSeconds ?? 0) * 1000, this.options.maxRetryAfterMs));
  }
}

function headersOf(request: HttpRequest, token: string | null, correlationId: string): Record<string, string> {
  return {
    Accept: 'application/json',
    'X-Correlation-Id': correlationId,
    ...(token !== null && { Authorization: `Bearer ${token}` }),
    ...(request.body !== undefined && { 'Content-Type': 'application/json' }),
    ...(request.idempotencyKey !== undefined && { 'Idempotency-Key': request.idempotencyKey }),
  };
}

function urlOf(request: HttpRequest): string {
  const params = new URLSearchParams();
  for (const [name, value] of Object.entries(request.query ?? {})) {
    const text = String(value ?? '');
    if (text !== '') {
      params.set(name, text);
    }
  }
  const query = params.toString();
  return query ? `${request.path}?${query}` : request.path;
}

async function errorOf(response: Response, sentCorrelationId: string): Promise<ApiError> {
  const body = await problemBody(response);
  const { correlationId, detail } = body;
  const retryAfter = response.headers.get('Retry-After') ?? '';
  return new ApiError({
    status: response.status,
    problem: problemFrom(response.status, body),
    correlationId:
      typeof correlationId === 'string' ? correlationId : (response.headers.get('X-Correlation-Id') ?? sentCorrelationId),
    detail: typeof detail === 'string' ? detail : undefined,
    retryAfterSeconds: /^\d+$/.test(retryAfter) ? Number(retryAfter) : undefined,
  });
}

/** Un error puede no traer JSON (p. ej. el 504 en HTML de nginx): se trata como un problema sin datos. */
async function problemBody(response: Response): Promise<Record<string, unknown>> {
  try {
    const body: unknown = await response.json();
    return typeof body === 'object' && body !== null ? (body as Record<string, unknown>) : {};
  } catch {
    return {};
  }
}
