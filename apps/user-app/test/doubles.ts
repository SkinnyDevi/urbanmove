/** Dobles de prueba comunes: fetch falso con sus respuestas, ids predecibles y reloj manual. */
import type { Cancel, Clock, Scheduler } from '../src/application/ports/devicePorts';
import { HttpClient, type FetchFn } from '../src/infrastructure/httpClient';
import { ServerClock } from '../src/infrastructure/serverClock';
import type { AddressBar } from '../src/interfaces/ui/router';
import { CORRELATION_ID, NOW, problemBody } from './fixtures';

export interface Call {
  url: string;
  init: RequestInit;
}

export type Reply = Response | Error | ((call: Call) => Response | Promise<Response>);

/** fetch falso que responde en orden y apunta las llamadas; si se le acaban las respuestas, falla el test. */
export function fakeFetch(replies: Reply[]): { fetchFn: FetchFn; calls: Call[] } {
  const calls: Call[] = [];
  const fetchFn: FetchFn = async (url, init) => {
    const call = { url, init };
    calls.push(call);
    const reply = replies.shift();
    if (reply === undefined) {
      throw new Error(`Unexpected request: ${init.method} ${url}`);
    }
    if (reply instanceof Error) {
      throw reply;
    }
    return typeof reply === 'function' ? reply(call) : reply;
  };
  return { fetchFn, calls };
}

/** Respuesta que nunca llega: solo termina si se aborta la petición, como hace fetch. */
export function hangingReply({ init }: Call): Promise<Response> {
  return new Promise((_resolve, reject) => {
    init.signal?.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')));
  });
}

export function json(status: number, body: unknown, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', ...headers } });
}

export function noContent(): Response {
  return new Response(null, { status: 204 });
}

export function problem(status: number, slug: string, extra: Record<string, unknown> = {}, headers: Record<string, string> = {}): Response {
  return json(status, problemBody(status, slug, extra), { 'Content-Type': 'application/problem+json', ...headers });
}

/** Generador de ids predecibles: `key-1`, `key-2`… */
export function sequence(prefix = 'key'): () => string {
  let count = 0;
  return () => `${prefix}-${++count}`;
}

/** Reloj y planificador que solo avanzan cuando el test lo dice: ningún test espera de verdad. */
export class ManualTime implements Clock, Scheduler {
  private time: number;
  private readonly tasks = new Map<number, { at: number; task: () => void }>();
  private lastId = 0;

  constructor(
    start: Date = NOW,
    private readonly synchronized = true,
  ) {
    this.time = start.getTime();
  }

  now(): Date {
    return new Date(this.time);
  }

  isSynchronized(): boolean {
    return this.synchronized;
  }

  after(ms: number, task: () => void): Cancel {
    const id = ++this.lastId;
    this.tasks.set(id, { at: this.time + ms, task });
    return () => void this.tasks.delete(id);
  }

  /** Tareas programadas que siguen vivas: sirve para comprobar que una pantalla no deja nada en marcha. */
  pendingTasks(): number {
    return this.tasks.size;
  }

  /** Avanza el reloj ejecutando en orden lo que venza, también lo que se programe por el camino. */
  async advance(ms: number): Promise<void> {
    const end = this.time + ms;
    await settle();
    for (let next = this.nextTask(end); next; next = this.nextTask(end)) {
      const [id, { at, task }] = next;
      this.tasks.delete(id);
      this.time = at;
      task();
      await settle();
    }
    this.time = end;
  }

  private nextTask(end: number) {
    return [...this.tasks].filter(([, { at }]) => at <= end).sort(([, a], [, b]) => a.at - b.at)[0];
  }
}

/** Deja terminar las promesas ya resueltas (incluida la lectura de una Response) sin esperar tiempo real. */
export async function settle(): Promise<void> {
  for (let turn = 0; turn < 5; turn++) {
    await new Promise<void>((resolve) => setImmediate(resolve));
  }
}

export interface FakeClientOptions {
  token?: string | null;
  /** Entre 0 y 1: el reparto de los reintentos. */
  random?: number;
}

/** HttpClient de verdad sobre un fetch falso, para probar cualquier adaptador y ver lo que envía. */
export function httpClient(replies: Reply[], { token = 'the-token', random = 0.5 }: FakeClientOptions = {}) {
  const time = new ManualTime();
  const { fetchFn, calls } = fakeFetch(replies);
  const rejectedTokens: string[] = [];
  /** Se puede cambiar a mitad de la prueba, como cuando entra otra persona. */
  const session = {
    current: token,
    token: () => session.current,
    reject: (rejected: string) => {
      rejectedTokens.push(rejected);
      return rejected === session.current;
    },
  };
  const clock = new ServerClock(() => time.now().getTime());
  const http = new HttpClient({ fetchFn, session, clock, scheduler: time, newId: () => CORRELATION_ID, random: () => random });
  return { http, calls, time, clock, session, rejectedTokens };
}

export function headersOf(call: Call): Record<string, string> {
  return call.init.headers as Record<string, string>;
}

/**
 * Barra de direcciones falsa que se comporta como la del navegador: la dirección cambia al momento, pero avisa en una
 * tarea posterior y solo si de verdad ha cambiado. `history` es lo que recorrería el botón Atrás.
 */
export class FakeAddressBar implements AddressBar {
  readonly history: string[];
  private readonly listeners: Array<() => void> = [];

  constructor(initial = '') {
    this.history = [initial];
  }

  read(): string {
    return this.history.at(-1)!;
  }

  goTo(link: string): void {
    this.change(link, () => this.history.push(link));
  }

  replaceWith(link: string): void {
    this.change(link, () => this.history.splice(-1, 1, link));
  }

  onChange(listener: () => void): void {
    this.listeners.push(listener);
  }

  private change(link: string, apply: () => void): void {
    if (link !== this.read()) {
      apply();
      setImmediate(() => this.listeners.forEach((listener) => listener()));
    }
  }
}
