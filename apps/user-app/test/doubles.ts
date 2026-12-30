/** Dobles de prueba comunes: ids predecibles y reloj manual. */
import type { Cancel, Clock, Scheduler } from '../src/application/ports/devicePorts';
import { NOW } from './fixtures';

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
