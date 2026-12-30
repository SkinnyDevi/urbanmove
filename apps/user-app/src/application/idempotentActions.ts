/** Da una Idempotency-Key a cada operación y la reutiliza si se repite tras un fallo dudoso, para no hacerla dos veces. */
import { ApiError, CancelledError } from './apiError';
import type { NewId } from './ports/devicePorts';

export interface Operation {
  /** Qué se hace y sobre qué, p. ej. `cancel-reservation:res-1`. Nunca lleva datos personales. */
  name: string;
  /** Lo que se envía. Solo se guarda su huella, así que puede incluir una contraseña. */
  data?: unknown;
}

export class IdempotentActions {
  /** Clave de las operaciones cuyo resultado se desconoce. */
  private readonly pending = new Map<string, string>();
  private readonly running = new Map<string, Promise<unknown>>();
  /** Cambia al cerrarse la sesión: lo que empezó antes ya no puede enviar nada más. */
  private sessionCount = 0;

  constructor(private readonly newKey: NewId) {}

  /**
   * Si la misma operación ya está en curso (doble clic), devuelve su promesa en vez de enviarla otra vez. Esa petición
   * sigue atada a la señal de la primera llamada: si se aborta, las dos reciben CancelledError.
   *
   * `isStillValid` es para lo que puede dejar de valer, como una reserva o un viaje: una clave retenida tras un fallo
   * dudoso devuelve lo que se creó entonces, que entretanto pudo cancelarse o terminar. Si ya no vale, la operación se
   * repite una sola vez con una clave nueva.
   */
  run<T>(
    operation: Operation,
    call: (idempotencyKey: string) => Promise<T>,
    isStillValid: (result: T) => boolean = () => true,
  ): Promise<T> {
    const id = `${operation.name}#${fingerprint(JSON.stringify(operation.data) ?? '')}`;
    const inProgress = this.running.get(id);
    if (inProgress) {
      return inProgress as Promise<T>;
    }
    const attempt = this.attempt(id, call, isStillValid).finally(() => release(this.running, id, attempt));
    this.running.set(id, attempt);
    return attempt;
  }

  /** Al cerrar la sesión: las claves son de quien las usó. */
  forgetAll(): void {
    this.sessionCount++;
    this.pending.clear();
    this.running.clear();
  }

  private async attempt<T>(id: string, call: (key: string) => Promise<T>, isStillValid: (result: T) => boolean): Promise<T> {
    const session = this.sessionCount;
    const retained = this.pending.get(id);
    const result = await this.send(id, retained ?? this.newKey(), call);
    const outdated = retained !== undefined && !isStillValid(result);
    return outdated && session === this.sessionCount ? this.send(id, this.newKey(), call) : result;
  }

  private async send<T>(id: string, key: string, call: (key: string) => Promise<T>): Promise<T> {
    this.pending.set(id, key);
    try {
      const result = await call(key);
      release(this.pending, id, key);
      return result;
    } catch (error) {
      if (!mayHaveBeenApplied(error)) {
        release(this.pending, id, key);
      }
      throw error;
    }
  }
}

function mayHaveBeenApplied(error: unknown): boolean {
  return error instanceof CancelledError || (error instanceof ApiError && error.isTransient());
}

/** Borra la entrada solo si sigue siendo la misma: tras forgetAll puede haber otra nueva con el mismo id. */
function release<V>(entries: Map<string, V>, id: string, value: V): void {
  if (entries.get(id) === value) {
    entries.delete(id);
  }
}

/**
 * Huella de 53 bits (cyrb53) para distinguir datos sin retenerlos en memoria. No es criptográfica: `crypto.subtle` no
 * existe en HTTP y aquí basta con que dos envíos distintos no se confundan.
 */
function fingerprint(text: string): string {
  let high = 0xdeadbeef;
  let low = 0x41c6ce57;
  for (let i = 0; i < text.length; i++) {
    const code = text.charCodeAt(i);
    high = Math.imul(high ^ code, 2654435761);
    low = Math.imul(low ^ code, 1597334677);
  }
  high = Math.imul(high ^ (high >>> 16), 2246822507) ^ Math.imul(low ^ (low >>> 13), 3266489909);
  low = Math.imul(low ^ (low >>> 16), 2246822507) ^ Math.imul(high ^ (high >>> 13), 3266489909);
  return (4294967296 * (2097151 & low) + (high >>> 0)).toString(36);
}
