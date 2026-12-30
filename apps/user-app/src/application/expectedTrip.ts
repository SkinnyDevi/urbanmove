/** Reserva o viaje que quizá exista aunque la app no llegara a saberlo. */
import type { ActiveTrip, CurrentTrip, TripInProgress } from './activeTrip';
import { ApiError, CancelledError, isDoubtful } from './apiError';
import type { Clock, RequestOptions, Scheduler } from './ports/devicePorts';
import { sleep } from './waiting';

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
  clock: Clock;
  scheduler: Scheduler;
}

/** Reserva o viaje que se ha pedido y del que aún no se sabe si existe, también si se salió de la pantalla a mitad. */
export class ExpectedTrip {
  /** `until` es la hora a partir de la cual ya no puede aparecer; mientras la petición sigue en marcha, no hay plazo. */
  private expected: { userId: string; goal: TripInProgress['kind']; until: number } | null = null;

  constructor(private readonly deps: ExpectedTripDependencies) {}

  /** Hace la petición y recuerda que se espera su resultado hasta saber qué ha pasado con ella. */
  async track<T>(userId: string, goal: TripInProgress['kind'], send: () => Promise<T>): Promise<T> {
    const since = this.now();
    this.expected = { userId, goal, until: Infinity };
    try {
      const result = await send();
      this.expected = null;
      return result;
    } catch (error) {
      const wait = lateBy(error, this.now() - since);
      this.expected = wait === null ? null : { userId, goal, until: this.now() + wait };
      throw error;
    }
  }

  isExpectedBy(userId: string): boolean {
    return this.goalOf(userId) !== null;
  }

  /** Trayecto en marcha; si se espera uno, insiste hasta que aparece o ya no puede aparecer. */
  async whereabouts(userId: string, { signal }: RequestOptions = {}): Promise<CurrentTrip> {
    for (let pause = FIRST_PAUSE_MS; ; pause = Math.min(pause * 2, MAX_PAUSE_MS)) {
      // Se mira antes de buscar: así siempre hay una búsqueda posterior al plazo.
      const goal = this.goalOf(userId);
      const trip = await this.deps.trips.current(userId, { signal });
      if (goal === null || meets(trip, goal)) {
        this.expected = null;
        return trip;
      }
      await sleep(this.deps.scheduler, pause, signal);
    }
  }

  private goalOf(userId: string): TripInProgress['kind'] | null {
    const { expected } = this;
    return expected?.userId === userId && this.now() < expected.until ? expected.goal : null;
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
  if (!(error instanceof CancelledError || isDoubtful(error))) {
    return null;
  }
  const wasCut = !(error instanceof ApiError) || error.status === 0 || elapsedMs >= CUT_ATTEMPT_MS;
  return wasCut ? LATE_CREATION_MS : LISTING_DELAY_MS;
}
