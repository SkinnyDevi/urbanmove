/** Reserva de la persona: hacerla, cancelarla y saber cómo ha terminado, que lo decide siempre el servicio. */
import { cancelledBySystem, isActiveReservation, remaining, type ActiveReservation, type Reservation } from '../domain/reservation';
import type { ActiveTrip } from './activeTrip';
import { ApiError, UserFacingError } from './apiError';
import { isDoubtful, type ClaimOptions, type ClaimResult, type TripInProgress, type VehicleClaims } from './fleetWorkflow';
import type { IdempotentActions } from './idempotentActions';
import type { Clock, RequestOptions, Scheduler } from './ports/devicePorts';
import type { ReservationReader, ReservationWriter } from './ports/tripPorts';
import { sleep } from './waiting';

/** La hora estimada del servidor se corrige sobre la marcha: se vuelve a mirar cuánto queda al menos así de a menudo. */
const EXPIRY_CHECK_MS = 30_000;
/** Pausas entre consultas mientras una reserva con el tiempo agotado sigue ACTIVE; la última se repite. */
const OVERDUE_PAUSES_MS = [1000, 2000, 4000, 8000, 15_000];

/** Cómo ha dejado de estar activa. */
export type Closure =
  /** Hay un viaje en marcha, o ya otra reserva. */
  | { kind: 'moved'; trip: TripInProgress }
  | { kind: 'ride-finished'; rideId: string }
  | { kind: 'expired' }
  | { kind: 'cancelled'; bySystem: boolean };

export interface FollowOptions extends RequestOptions {
  /** Consulta ya, sin esperar a la hora de caducidad. */
  checkNow?: boolean;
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
      const closure = isDoubtful(error) ? await this.closureOf(reservation, options) : null;
      if (!closure) {
        throw error;
      }
      return closure;
    }
    const closure = await this.closureOf(reservation, options);
    if (!closure) {
      throw new UserFacingError('No se ha podido comprobar cómo está la reserva. Inténtalo de nuevo.');
    }
    return closure;
  }

  /** Espera a que deje de estar activa. Que el tiempo llegue a cero solo es la señal para empezar a preguntar. */
  async whenClosed(reservation: ActiveReservation, { signal, checkNow = false }: FollowOptions = {}): Promise<Closure> {
    let isDue = checkNow;
    for (let overdue = 0; ; ) {
      const left = this.millisecondsLeft(reservation);
      if (isDue || left === 0) {
        const closure = await this.closureOf(reservation, { signal });
        if (closure) {
          return closure;
        }
        isDue = false;
      }
      const pause = left > 0 ? Math.min(left, EXPIRY_CHECK_MS) : OVERDUE_PAUSES_MS[Math.min(overdue++, OVERDUE_PAUSES_MS.length - 1)];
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

  /** null mientras siga activa o no se pueda saber. */
  private async closureOf({ reservationId, userId }: ActiveReservation, { signal }: RequestOptions): Promise<Closure | null> {
    try {
      const reservation = await this.deps.reservations.byId(reservationId, { signal });
      return isActiveReservation(reservation) ? null : await this.explain(reservation, userId, signal);
    } catch (error) {
      if (error instanceof ApiError && error.isTransient()) {
        return null;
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
