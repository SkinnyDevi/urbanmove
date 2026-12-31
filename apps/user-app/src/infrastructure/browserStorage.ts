/** Lo que la app guarda en el navegador: el token y el trayecto pendiente (solo en la pestaña) y la marca de baja a medias. */
import type { ClosureMarks, PendingTrip, PendingTripStore, TokenStore } from '../application/ports/devicePorts';

const TOKEN_KEY = 'urbanmove.user.token';
const PENDING_TRIP_PREFIX = 'urbanmove.user.pendingTrip.';
const CLOSURE_PREFIX = 'urbanmove.user.closure.';

/** Si el navegador bloquea el almacenamiento, lo que no se puede escribir se guarda en memoria y se pierde al recargar. */
export class TolerantStorage {
  private readonly unsaved = new Map<string, string>();

  constructor(private readonly storage: () => Storage) {}

  get(key: string): string | null {
    return this.unsaved.get(key) ?? this.attempt((storage) => storage.getItem(key)) ?? null;
  }

  set(key: string, value: string): void {
    this.unsaved.set(key, value);
    this.attempt((storage) => {
      storage.setItem(key, value);
      this.unsaved.delete(key);
    });
  }

  remove(key: string): void {
    this.unsaved.delete(key);
    this.attempt((storage) => storage.removeItem(key));
  }

  private attempt<T>(use: (storage: Storage) => T): T | undefined {
    try {
      return use(this.storage());
    } catch {
      return undefined;
    }
  }
}

/** En sessionStorage: se borra al cerrar la pestaña. */
export class StoredToken implements TokenStore {
  constructor(private readonly storage: TolerantStorage) {}

  load(): string | null {
    return this.storage.get(TOKEN_KEY);
  }

  save(token: string): void {
    this.storage.set(TOKEN_KEY, token);
  }

  clear(): void {
    this.storage.remove(TOKEN_KEY);
  }
}

/** En sessionStorage: otra pestaña no espera por lo que se pidió en esta. */
export class StoredPendingTrip implements PendingTripStore {
  constructor(private readonly storage: TolerantStorage) {}

  load(userId: string): PendingTrip | null {
    return parsePendingTrip(userId, this.storage.get(PENDING_TRIP_PREFIX + userId));
  }

  save({ userId, goal, until }: PendingTrip): void {
    this.storage.set(PENDING_TRIP_PREFIX + userId, JSON.stringify({ goal, until }));
  }

  clear(userId: string): void {
    this.storage.remove(PENDING_TRIP_PREFIX + userId);
  }
}

/** Lo puede haber escrito otra versión de la app: si no se entiende, es como si no hubiera nada. */
function parsePendingTrip(userId: string, saved: string | null): PendingTrip | null {
  try {
    const { goal, until } = JSON.parse(saved ?? '{}') as Record<string, unknown>;
    const isKnownGoal = goal === 'riding' || goal === 'reserved';
    const isDeadline = typeof until === 'number' && Number.isFinite(until);
    return isKnownGoal && isDeadline ? { userId, goal, until } : null;
  } catch {
    return null;
  }
}

/** En localStorage y por persona: sobrevive a recargas, a cerrar la pestaña y a que entre otra cuenta. */
export class StoredClosureMarks implements ClosureMarks {
  constructor(private readonly storage: TolerantStorage) {}

  mark(userId: string): void {
    this.storage.set(CLOSURE_PREFIX + userId, 'pending');
  }

  isMarked(userId: string): boolean {
    return this.storage.get(CLOSURE_PREFIX + userId) !== null;
  }

  clear(userId: string): void {
    this.storage.remove(CLOSURE_PREFIX + userId);
  }
}
