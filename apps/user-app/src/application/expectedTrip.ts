/** Reserva o viaje que quizá exista aunque la app no llegara a saberlo. */
import type { ActiveTrip, CurrentTrip, TripInProgress } from './activeTrip';
import { ApiError, CancelledError, isDoubtful } from './apiError';
import type { Clock, PendingTripStore, RequestOptions, Scheduler } from './ports/devicePorts';
import { sleep } from './waiting';

/** Lo que puede durar la petición: tres intentos de 3 s y las pausas entre ellos, de hasta 5 s si el servicio las pide. */
const REQUEST_MS = 20_000;
/** Tras el corte del cliente, lo que aún puede tardar rides en guardar el viaje: consulta antes otros dos servicios. */
const LATE_CREATION_MS = 20_000;
/** Cuando el servicio sí ha respondido, basta con lo que tarda el listado en mostrar algo recién creado. */
const LISTING_DELAY_MS = 4000;
/** Si la petición ha durado más, el cliente cortó algún intento sin respuesta, aunque la última sí llegara. */
const CUT_ATTEMPT_MS = 3000;
const FIRST_PAUSE_MS = 500;
const MAX_PAUSE_MS = 3000;

export interface ExpectedTripDependencies {
  trips: Pick<ActiveTrip, 'current'>;
  /** Sobrevive a una recarga, que corta la petición igual que salir de la pantalla. */
  pending: PendingTripStore;
  clock: Clock;
  scheduler: Scheduler;
}

/** Recuerda lo que se ha pedido hasta saber si existe, también si se sale de la pantalla o se recarga la página a mitad. */
export class ExpectedTrip {
  constructor(private readonly deps: ExpectedTripDependencies) {}

  /** Hace la petición y espera su resultado hasta saber qué ha pasado con ella. */
  async track<T>(userId: string, goal: TripInProgress['kind'], send: () => Promise<T>): Promise<T> {
    const { pending } = this.deps;
    const startedAt = this.now();
    const expectFor = (ms: number) => pending.save({ userId, goal, until: this.now() + ms });
    expectFor(REQUEST_MS + LATE_CREATION_MS);
    try {
      const result = await send();
      pending.clear();
      return result;
    } catch (error) {
      const wait = lateBy(error, this.now() - startedAt);
      if (wait === null) {
        pending.clear();
      } else {
        expectFor(wait);
      }
      throw error;
    }
  }

  isExpectedBy(userId: string): boolean {
    return this.goalOf(userId) !== null;
  }

  /** Trayecto en marcha; si se espera uno, insiste hasta que aparece o ya no puede aparecer. */
  async whereabouts(userId: string, { signal }: RequestOptions = {}): Promise<CurrentTrip> {
    let goal = this.goalOf(userId);
    for (let pause = FIRST_PAUSE_MS; ; pause = Math.min(pause * 2, MAX_PAUSE_MS)) {
      const trip = await this.deps.trips.current(userId, { signal });
      if (goal === null || meets(trip, goal)) {
        this.settle(userId);
        return trip;
      }
      await sleep(this.deps.scheduler, pause, signal);
      // Se mira antes de buscar: así siempre hay una búsqueda posterior al plazo.
      goal = this.goalOf(userId, true);
    }
  }

  /** Recién abierta la app solo se tiene la hora del dispositivo: con ella no se da el plazo por vencido sin buscar antes. */
  private goalOf(userId: string, isTimeKnown = this.deps.clock.isSynchronized()): TripInProgress['kind'] | null {
    const expected = this.deps.pending.load();
    if (expected?.userId !== userId) {
      return null;
    }
    return !isTimeKnown || this.now() < expected.until ? expected.goal : null;
  }

  /** Solo lo de esta persona: en la misma pestaña puede haber entrado otra, y la primera puede volver. */
  private settle(userId: string): void {
    if (this.deps.pending.load()?.userId === userId) {
      this.deps.pending.clear();
    }
  }

  private now(): number {
    return this.deps.clock.now().getTime();
  }
}

/** Quien quería reservar se da por servido con un viaje; quien pidió un viaje no, si solo aparece su reserva. */
export function meets(trip: CurrentTrip, goal: TripInProgress['kind']): trip is TripInProgress {
  return goal === 'riding' ? trip.kind === 'riding' : trip.kind !== 'none';
}

/** Cuánto puede tardar aún en aparecer lo que se pidió, o null si es seguro que no se ha creado. */
function lateBy(error: unknown, elapsedMs: number): number | null {
  const wasCut = elapsedMs >= CUT_ATTEMPT_MS;
  if (error instanceof CancelledError || isDoubtful(error)) {
    const isUnanswered = error instanceof CancelledError || error.status === 0;
    return isUnanswered || wasCut ? LATE_CREATION_MS : LISTING_DELAY_MS;
  }
  return wasCut && isConflictWithItself(error) ? LISTING_DELAY_MS : null;
}

/** Rechazos que puede provocar un intento anterior de la misma petición, si llegó a ocupar el vehículo o a usar la reserva. */
function isConflictWithItself(error: unknown): boolean {
  const kind = error instanceof ApiError ? error.problem.kind : null;
  return kind === 'vehicle-not-available' || kind === 'invalid-state-transition';
}
