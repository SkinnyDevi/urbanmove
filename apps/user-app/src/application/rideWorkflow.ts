/** Viaje de la persona: empezarlo, terminarlo y encontrar el que quizá empezó aunque la app no llegara a saberlo. */
import { isActiveRide } from '../domain/ride';
import { retryUntilFound } from './activeSearch';
import type { ActiveTrip, CurrentTrip } from './activeTrip';
import { ApiError, CancelledError, UserFacingError } from './apiError';
import { isDoubtful, meets, type ClaimOptions, type ClaimResult, type TripInProgress, type VehicleClaims } from './fleetWorkflow';
import type { IdempotentActions } from './idempotentActions';
import type { Clock, RequestOptions, Scheduler } from './ports/devicePorts';
import type { NewRide, RideEnd, RideReader, RideWriter } from './ports/tripPorts';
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
  private expected: { userId: string; goal: TripInProgress['kind']; since: number; until: number } | null = null;

  constructor(private readonly deps: ExpectedTripDependencies) {}

  /** Justo antes de pedirlo. */
  expect(userId: string, goal: TripInProgress['kind']): void {
    this.expected = { userId, goal, since: this.now(), until: Infinity };
  }

  /** La petición ha acabado mal o se ha abandonado: si aun así pudo crearse algo, queda un plazo en el que puede aparecer. */
  failed(error: unknown): void {
    if (!this.expected || !(error instanceof CancelledError || isDoubtful(error))) {
      this.settle();
      return;
    }
    const wasCut = !(error instanceof ApiError) || error.status === 0 || this.now() - this.expected.since >= CUT_ATTEMPT_MS;
    this.expected.until = this.now() + (wasCut ? LATE_CREATION_MS : LISTING_DELAY_MS);
  }

  settle(): void {
    this.expected = null;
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
        this.settle();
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

export interface RideDependencies {
  rides: Pick<RideReader, 'byId'> & RideWriter;
  claims: Pick<VehicleClaims, 'claim'>;
  trips: Pick<ActiveTrip, 'record'>;
  actions: IdempotentActions;
  scheduler: Scheduler;
}

export class RideWorkflow {
  constructor(private readonly deps: RideDependencies) {}

  start(userId: string, ride: NewRide, options: ClaimOptions = {}): Promise<ClaimResult> {
    const { vehicleId } = ride;
    return this.deps.claims.claim({ ...options, userId, vehicleId, goal: 'riding', send: () => this.create(ride, options.signal) });
  }

  /** Acaba bien si el viaje queda terminado, sea por esta petición o por otra anterior. */
  async finish(end: RideEnd, { signal }: RequestOptions = {}): Promise<void> {
    const { actions, rides, trips } = this.deps;
    try {
      await actions.run({ name: `finish-ride:${end.rideId}`, data: end }, (key) => rides.finish(end, key, { signal }));
    } catch (error) {
      if (!(await this.hadFinished(error, end.rideId, signal))) {
        throw error;
      }
    }
    trips.record({ kind: 'none' });
  }

  private async create(newRide: NewRide, signal?: AbortSignal): Promise<TripInProgress> {
    const { actions, rides } = this.deps;
    const send = (key: string) => rides.start(newRide, key, { signal });
    const operation = { name: `start-ride:${newRide.vehicleId}`, data: { reservationId: newRide.reservationId } };
    const ride = await actions.run(operation, send, isActiveRide);
    if (!isActiveRide(ride)) {
      throw new UserFacingError('Ese viaje ya había terminado. Vuelve a intentarlo.');
    }
    return { kind: 'riding', ride };
  }

  private async hadFinished(error: unknown, rideId: string, signal?: AbortSignal): Promise<boolean> {
    if (error instanceof ApiError && error.problem.kind === 'invalid-state-transition') {
      return true;
    }
    if (!isDoubtful(error)) {
      return false;
    }
    const findFinished = async () => {
      const ride = await this.deps.rides.byId(rideId, { signal });
      return isActiveRide(ride) ? null : ride;
    };
    try {
      return (await retryUntilFound(findFinished, this.deps.scheduler, signal)) !== null;
    } catch (searchError) {
      if (searchError instanceof CancelledError) {
        throw searchError;
      }
      return false;
    }
  }
}
