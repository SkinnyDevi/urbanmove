/** Reserva de la persona: hacerla, cancelarla y saber cómo ha terminado, que lo decide siempre el servicio. */
import { cancelledBySystem, isActiveReservation, remaining, type ActiveReservation, type Reservation } from '../domain/reservation';
import type { ActiveTrip, TripInProgress } from './activeTrip';
import { ApiError, isDoubtful, UserFacingError } from './apiError';
import type { IdempotentActions } from './idempotentActions';
import type { Clock, RequestOptions, Scheduler } from './ports/devicePorts';
import type { ReservationReader, ReservationWriter } from './ports/tripPorts';
import type { ClaimOptions, ClaimResult, VehicleClaims } from './vehicleClaims';
import { sleep } from './waiting';

/** La hora estimada del servidor se corrige sobre la marcha: se vuelve a mirar cuánto queda al menos así de a menudo. */
const EXPIRY_CHECK_MS = 30_000;
/** Pausas entre consultas mientras una reserva con el tiempo agotado sigue ACTIVE, o no se puede saber; la última se repite. */
const CHECK_PAUSES_MS = [1000, 2000, 4000, 8000, 15_000];

/** Cómo ha dejado de estar activa. */
export type Closure =
  /** Hay un viaje en marcha, o ya otra reserva. */
  | { kind: 'moved'; trip: TripInProgress }
  | { kind: 'ride-finished'; rideId: string }
  | { kind: 'expired' }
  | { kind: 'cancelled'; bySystem: boolean };

/** Lo que se sabe al consultarla. */
type Check = Closure | { kind: 'active' } | { kind: 'unknown' };

export interface FollowOptions extends RequestOptions {
  /** Consulta ya, sin esperar a la hora de caducidad. */
  checkNow?: boolean;
  /** Cada vez que se consulta y sigue activa. */
  onActive?: () => void;
}

export interface ReservationDependencies {
  reservations: Pick<ReservationReader, 'byId'> & Pick<ReservationWriter, 'create'>;
  claims: Pick<VehicleClaims, 'claim'>;
  trips: Pick<ActiveTrip, 'known' | 'current' | 'findRide' | 'record' | 'cancel'>;
  actions: IdempotentActions;
  clock: Clock;
  scheduler: Scheduler;
}

export class ReservationWorkflow {
  constructor(private readonly deps: ReservationDependencies) {}

  async reserve(userId: string, vehicleId: string, options: ClaimOptions = {}): Promise<ClaimResult> {
    const { signal } = options;
    // reservations admite reservar en pleno viaje, pero la reserva taparía el viaje en marcha.
    const ride = this.deps.trips.known().kind === 'riding' ? await this.deps.trips.findRide(userId, { signal }) : null;
    if (ride) {
      return { kind: 'trip', trip: { kind: 'riding', ride } };
    }
    return this.deps.claims.claim({ ...options, userId, vehicleId, goal: 'reserved', send: () => this.create(vehicleId, signal) });
  }

  /** Si resulta que ya no estaba activa, dice qué fue de ella en vez de fallar. */
  async cancel(reservation: ActiveReservation, reason: string | undefined, options: RequestOptions = {}): Promise<Closure> {
    try {
      const result = await this.deps.trips.cancel(reservation.reservationId, reason, options);
      if (result.kind === 'cancelled') {
        return { kind: 'cancelled', bySystem: false };
      }
    } catch (error) {
      const check = isDoubtful(error) ? await this.check(reservation, options) : null;
      if (!check || !isClosed(check)) {
        throw error;
      }
      return check;
    }
    const check = await this.check(reservation, options);
    if (!isClosed(check)) {
      throw new UserFacingError('No se ha podido comprobar cómo está la reserva. Inténtalo de nuevo.');
    }
    return check;
  }

  /** Espera a que deje de estar activa. Que el tiempo llegue a cero solo es la señal para empezar a preguntar. */
  async whenClosed(reservation: ActiveReservation, { signal, checkNow = false, onActive }: FollowOptions = {}): Promise<Closure> {
    let isDue = checkNow;
    for (let asked = 0; ; ) {
      if (isDue || this.millisecondsLeft(reservation) === 0) {
        const check = await this.check(reservation, { signal });
        if (isClosed(check)) {
          return check;
        }
        if (check.kind === 'active') {
          onActive?.();
        }
        // Si no se ha podido saber, puede que ya esté cerrada: no vale esperar a que se le acabe el tiempo.
        isDue = check.kind === 'unknown';
      }
      const left = this.millisecondsLeft(reservation);
      const isPressing = isDue || left === 0;
      const pause = isPressing ? CHECK_PAUSES_MS[Math.min(asked, CHECK_PAUSES_MS.length - 1)] : Math.min(left, EXPIRY_CHECK_MS);
      asked = isPressing ? asked + 1 : 0;
      await sleep(this.deps.scheduler, pause, signal);
    }
  }

  private millisecondsLeft({ expiresAt }: ActiveReservation): number {
    return remaining(expiresAt, this.deps.clock.now()) * 1000;
  }

  private async create(vehicleId: string, signal?: AbortSignal): Promise<TripInProgress> {
    const { actions, reservations } = this.deps;
    const send = (key: string) => reservations.create(vehicleId, key, { signal });
    const reservation = await actions.run({ name: `reserve:${vehicleId}` }, send, isActiveReservation);
    if (!isActiveReservation(reservation)) {
      throw new UserFacingError('La reserva ya no está activa. Vuelve a intentarlo o elige otro vehículo.');
    }
    return { kind: 'reserved', reservation };
  }

  private async check({ reservationId, userId }: ActiveReservation, { signal }: RequestOptions): Promise<Check> {
    try {
      const reservation = await this.deps.reservations.byId(reservationId, { signal });
      return isActiveReservation(reservation) ? { kind: 'active' } : await this.explain(reservation, userId, signal);
    } catch (error) {
      if (error instanceof ApiError && error.isTransient()) {
        return { kind: 'unknown' };
      }
      throw error;
    }
  }

  private async explain(closed: Exclude<Reservation, ActiveReservation>, userId: string, signal?: AbortSignal): Promise<Closure> {
    const { trips } = this.deps;
    if (closed.status === 'CONVERTED') {
      const ride = await trips.findRide(userId, { knownId: closed.rideId, signal });
      trips.record(ride ? { kind: 'riding', ride } : { kind: 'none' });
      return ride ? { kind: 'moved', trip: { kind: 'riding', ride } } : { kind: 'ride-finished', rideId: closed.rideId };
    }
    // El sistema cancela la reserva de quien ha empezado un viaje con otro vehículo: entonces lo que importa es el viaje.
    const trip = await trips.current(userId, { signal });
    if (trip.kind !== 'none') {
      return { kind: 'moved', trip };
    }
    return closed.status === 'EXPIRED' ? { kind: 'expired' } : { kind: 'cancelled', bySystem: cancelledBySystem(closed) };
  }
}

function isClosed(check: Check): check is Closure {
  return check.kind !== 'active' && check.kind !== 'unknown';
}
