/** Cliente HTTP: JWT, X-Correlation-Id, timeout de 3 s y reintentos con backoff exponencial y jitter (AGENTS.md 6). */
import { ApiError, CancelledError, type ApiFailure } from '../application/apiError';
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

export type FetchFn = (url: string, init: RequestInit) => Promise<Response>;

/** Sesión con la que se firman las peticiones. */
export interface TokenHolder {
  token(): string | null;
  /** El servicio ha respondido 401 a una petición firmada con este token; false si ya no era el de la sesión actual. */
  reject(token: string): boolean;
}

export interface HttpDependencies {
  fetchFn: FetchFn;
  session: TokenHolder;
  clock: ServerClock;
  scheduler: Scheduler;
  newId: NewId;
  /** Entre 0 y 1, para repartir los reintentos. */
  random: () => number;
}

const TIMEOUT_MS = 3000;
const MAX_ATTEMPTS = 3;
const BASE_DELAY_MS = 300;
/** Si Retry-After pide más que esto no se reintenta: la persona prefiere ver el error y decidir. */
const MAX_RETRY_AFTER_MS = 5000;

export class HttpClient {
  constructor(private readonly deps: HttpDependencies) {}

  async send<T>(request: HttpRequest): Promise<T> {
    const correlationId = this.deps.newId();
    const token = request.anonymous ? null : this.deps.session.token();
    const attempts = request.method === 'PATCH' ? 1 : MAX_ATTEMPTS;
    let hasLostAttempt = false;
    for (let attempt = 1; ; attempt++) {
      try {
        const answer = await this.once<T>(request, token, correlationId);
        this.assertSameSession(request, token);
        return answer;
      } catch (error) {
        if (!(error instanceof ApiError)) {
          throw error;
        }
        if (!canRetry(error) || attempt >= attempts) {
          throw hasLostAttempt ? error.afterLostAttempt() : error;
        }
        hasLostAttempt ||= error.status === 0;
        await sleep(this.deps.scheduler, this.pauseAfter(attempt, error), request.signal);
      }
      this.assertSameSession(request, token);
    }
  }

  /** Si ha salido o ha entrado otra persona, ni se le entregan los datos de la anterior ni se repite la petición en su nombre. */
  private assertSameSession(request: HttpRequest, token: string | null): void {
    if (!request.anonymous && token !== this.deps.session.token()) {
      throw new CancelledError();
    }
  }

  private async once<T>(request: HttpRequest, token: string | null, correlationId: string): Promise<T> {
    const controller = new AbortController();
    const abort = () => controller.abort();
    if (request.signal?.aborted) {
      throw new CancelledError();
    }
    request.signal?.addEventListener('abort', abort, { once: true });
    const cancelTimeout = this.deps.scheduler.after(TIMEOUT_MS, abort);
    try {
      const response = await this.exchange(request, headersOf(request, token, correlationId), controller.signal);
      return await this.read<T>(response, token, correlationId);
    } catch (error) {
      if (request.signal?.aborted) {
        throw new CancelledError();
      }
      throw error instanceof ApiError || error instanceof CancelledError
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
    const failure = await failureOf(response, correlationId);
    const closedSession = token !== null && rejectsToken(failure);
    if (closedSession && !this.deps.session.reject(token)) {
      throw new CancelledError();
    }
    throw new ApiError({ ...failure, closedSession });
  }

  private pauseAfter(attempt: number, error: ApiError): number {
    const ceiling = BASE_DELAY_MS * 2 ** (attempt - 1);
    const backoff = Math.round(ceiling / 2 + this.deps.random() * (ceiling / 2));
    return Math.max(backoff, retryAfterMs(error));
  }
}

function canRetry(error: ApiError): boolean {
  return error.isTransient() && retryAfterMs(error) <= MAX_RETRY_AFTER_MS;
}

function retryAfterMs(error: ApiError): number {
  return (error.retryAfterSeconds ?? 0) * 1000;
}

/** Equivocarse de contraseña también es un 401, pero no significa que el token haya dejado de valer. */
function rejectsToken({ status, problem }: ApiFailure): boolean {
  return status === 401 && problem.kind !== 'invalid-credentials';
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

async function failureOf(response: Response, sentCorrelationId: string): Promise<ApiFailure> {
  const body = await problemBody(response);
  const { correlationId, detail } = body;
  const retryAfter = response.headers.get('Retry-After') ?? '';
  return {
    status: response.status,
    problem: problemFrom(response.status, body),
    correlationId:
      typeof correlationId === 'string' ? correlationId : (response.headers.get('X-Correlation-Id') ?? sentCorrelationId),
    detail: typeof detail === 'string' ? detail : undefined,
    retryAfterSeconds: /^\d+$/.test(retryAfter) ? Number(retryAfter) : undefined,
  };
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
