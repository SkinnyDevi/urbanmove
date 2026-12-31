/** Esperas cancelables con una señal: pausa, tarea periódica, promesa compartida que se puede abandonar y señal más corta que otra. */
import { CancelledError } from './apiError';
import type { Cancel, Scheduler } from './ports/devicePorts';

export function sleep(scheduler: Scheduler, ms: number, signal?: AbortSignal): Promise<void> {
  let cancel: Cancel = () => undefined;
  const elapsed = new Promise<void>((resolve) => {
    cancel = scheduler.after(ms, resolve);
  });
  return abandonable(elapsed, signal).finally(() => cancel());
}

export interface Period {
  ms: number;
  /** Al abortarla, deja de repetirse. */
  signal: AbortSignal;
}

/** Repite la tarea cada `ms` hasta que se aborta la señal; la primera vez, pasado el primer intervalo. */
export function every(scheduler: Scheduler, { ms, signal }: Period, task: () => void): void {
  if (signal.aborted) {
    return;
  }
  const tick = () => {
    try {
      task();
    } finally {
      // Aunque falle una vez, la siguiente puede ir bien; el error sigue su camino hasta la consola.
      if (!signal.aborted) {
        cancel = scheduler.after(ms, tick);
      }
    }
  };
  let cancel = scheduler.after(ms, tick);
  signal.addEventListener('abort', () => cancel(), { once: true });
}

/** Controlador para algo que puede acabar antes que la pantalla, como una lista que se sustituye, y que se aborta con ella. */
export function abortableWithin(parent: AbortSignal): AbortController {
  const own = new AbortController();
  if (parent.aborted) {
    own.abort();
  }
  parent.addEventListener('abort', () => own.abort(), { once: true, signal: own.signal });
  return own;
}

/** Rechaza con CancelledError al abortar la señal, sin cancelar el trabajo, que otras pantallas pueden estar esperando. */
export function abandonable<T>(work: Promise<T>, signal?: AbortSignal): Promise<T> {
  if (!signal) {
    return work;
  }
  return new Promise<T>((resolve, reject) => {
    const abandon = () => reject(new CancelledError());
    if (signal.aborted) {
      abandon();
    }
    signal.addEventListener('abort', abandon, { once: true });
    work.then(resolve, reject).finally(() => signal.removeEventListener('abort', abandon));
  });
}
