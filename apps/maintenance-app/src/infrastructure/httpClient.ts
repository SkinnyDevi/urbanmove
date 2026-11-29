/** Cliente HTTP: JWT, X-Correlation-Id, timeout de 3 s y reintentos con backoff exponencial y jitter (AGENTS.md 6). */
import { ApiError, type FieldError } from '../application/apiError';

export interface HttpRequest {
  method: 'GET' | 'POST';
  path: string;
  query?: Record<string, string | number | undefined>;
  body?: unknown;
  idempotencyKey?: string;
}

export interface HttpOptions {
  timeoutMs: number;
  attempts: number;
  baseDelayMs: number;
}

export type FetchFn = (url: string, init: RequestInit) => Promise<Response>;

export const DEFAULT_OPTIONS: HttpOptions = { timeoutMs: 3000, attempts: 3, baseDelayMs: 300 };

export class HttpClient {
  constructor(
    private readonly fetchFn: FetchFn,
    private readonly token: () => string | null,
    private readonly newId: () => string,
    private readonly options: HttpOptions = DEFAULT_OPTIONS,
    private readonly sleep: (ms: number) => Promise<void> = (ms) => new Promise((resolve) => setTimeout(resolve, ms)),
    private readonly random: () => number = Math.random,
  ) {}

  async send<T>(request: HttpRequest): Promise<T> {
    const correlationId = this.newId();
    let lastError: ApiError = ApiError.network(correlationId, 'no attempt made');
    for (let attempt = 1; attempt <= this.options.attempts; attempt++) {
      try {
        return await this.once<T>(request, correlationId);
      } catch (error) {
        lastError = error instanceof ApiError ? error : ApiError.network(correlationId, String(error));
        if (!lastError.isTransient() || attempt === this.options.attempts) {
          throw lastError;
        }
        await this.sleep(this.backoff(attempt));
      }
    }
    throw lastError;
  }

  private async once<T>(request: HttpRequest, correlationId: string): Promise<T> {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), this.options.timeoutMs);
    try {
      const response = await this.fetchFn(urlOf(request), {
        method: request.method,
        headers: this.headers(request, correlationId),
        body: request.body === undefined ? undefined : JSON.stringify(request.body),
        signal: controller.signal,
      });
      if (!response.ok) {
        throw await problemOf(response, correlationId);
      }
      return (response.status === 204 ? undefined : await response.json()) as T;
    } catch (error) {
      if (error instanceof ApiError) {
        throw error;
      }
      throw ApiError.network(correlationId, controller.signal.aborted ? 'timeout' : String(error));
    } finally {
      clearTimeout(timer);
    }
  }

  private headers(request: HttpRequest, correlationId: string): Record<string, string> {
    const headers: Record<string, string> = { Accept: 'application/json', 'X-Correlation-Id': correlationId };
    const token = this.token();
    if (token) {
      headers.Authorization = `Bearer ${token}`;
    }
    if (request.body !== undefined) {
      headers['Content-Type'] = 'application/json';
    }
    if (request.idempotencyKey) {
      headers['Idempotency-Key'] = request.idempotencyKey;
    }
    return headers;
  }

  private backoff(attempt: number): number {
    const ceiling = this.options.baseDelayMs * 2 ** (attempt - 1);
    return Math.round(ceiling / 2 + this.random() * (ceiling / 2));
  }
}

function urlOf(request: HttpRequest): string {
  const params = new URLSearchParams();
  for (const [name, value] of Object.entries(request.query ?? {})) {
    if (value !== undefined && value !== '') {
      params.set(name, String(value));
    }
  }
  const query = params.toString();
  return query ? `${request.path}?${query}` : request.path;
}

async function problemOf(response: Response, correlationId: string): Promise<ApiError> {
  let problem: Record<string, unknown> = {};
  try {
    problem = (await response.json()) as Record<string, unknown>;
  } catch {
    problem = {};
  }
  const { type, title, detail, correlationId: fromServer, errors, status: _status, instance: _instance, ...extra } = problem;
  return new ApiError(
    response.status,
    typeof type === 'string' ? type : 'about:blank',
    typeof title === 'string' ? title : response.statusText || `HTTP ${response.status}`,
    typeof detail === 'string' ? detail : undefined,
    typeof fromServer === 'string' ? fromServer : (response.headers.get('X-Correlation-Id') ?? correlationId),
    Array.isArray(errors) ? (errors as FieldError[]) : [],
    extra,
  );
}
