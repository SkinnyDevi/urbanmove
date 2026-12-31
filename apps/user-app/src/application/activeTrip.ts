/** Trayecto en marcha de la persona: su viaje activo o, si no lo hay, su reserva activa; y cómo cancelar la reserva. */
import { cancellationReasonProblem, isActiveReservation, type ActiveReservation, type Reservation } from '../domain/reservation';
import { isActiveRide, type ActiveRide } from '../domain/ride';
import { findActive, retryUntilFound } from './activeSearch';
import { ApiError, UserFacingError } from './apiError';
import type { IdempotentActions } from './idempotentActions';
import type { RequestOptions, Scheduler } from './ports/devicePorts';
import type { ReservationReader, ReservationWriter, RideReader } from './ports/tripPorts';

export type CurrentTrip =
  | { kind: 'riding'; ride: ActiveRide }
  | { kind: 'reserved'; reservation: ActiveReservation }
  | { kind: 'none' };

export type TripInProgress = Exclude<CurrentTrip, { kind: 'none' }>;

export function vehicleOf(trip: CurrentTrip): string | null {
  switch (trip.kind) {
    case 'riding':
      return trip.ride.vehicleId;
    case 'reserved':
      return trip.reservation.vehicleId;
    case 'none':
      return null;
  }
}

export type CancelResult =
  | { kind: 'cancelled'; reservation: Reservation }
  /** Ya no estaba activa: caducó, se canceló o se convirtió en viaje. Conviene volver a llamar a current. */
  | { kind: 'no-longer-active'; currentState?: string };

export interface FindOptions extends RequestOptions {
  /** Id que trae un 409 (existingRideId, existingReservationId). */
  knownId?: string;
}

export interface ActiveTripDependencies {
  rides: RideReader;
  reservations: ReservationReader & Pick<ReservationWriter, 'cancel'>;
  actions: IdempotentActions;
  scheduler: Scheduler;
}

const noTrip = (): CurrentTrip => ({ kind: 'none' });

export class ActiveTrip {
  private trip = noTrip();
  /** Cuántas veces se ha anotado algo desde fuera: es más reciente que cualquier búsqueda que ya estuviera en marcha. */
  private recordings = 0;
  /** Las búsquedas se numeran al empezar: la que empezó después sabe más, termine cuando termine. */
  private lastSearch = 0;
  private lastSearchApplied = 0;
  private readonly listeners = new Set<(trip: CurrentTrip) => void>();
  /** Con las que ha empezado un viaje. Si este dura poco, siguen ACTIVE después de terminarlo. */
  private readonly usedReservations = new Set<string>();

  constructor(private readonly deps: ActiveTripDependencies) {}

  /** Lo último que se sabe, sin preguntar a los servicios. */
  known(): CurrentTrip {
    return this.trip;
  }

  /** Anota lo que acaba de responder un servicio (reserva creada, viaje empezado o terminado): el listado va con retraso. */
  record(trip: CurrentTrip): void {
    this.recordings++;
    this.publish(trip);
  }

  subscribe(listener: (trip: CurrentTrip) => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  /** Mira antes el viaje que la reserva, porque esta sigue ACTIVE hasta que reservations se entera de que empezó. */
  async current(userId: string, options: RequestOptions = {}): Promise<CurrentTrip> {
    const { recordings } = this;
    const search = ++this.lastSearch;
    const found = await this.search(userId, options);
    if (this.recordings === recordings && search > this.lastSearchApplied) {
      this.lastSearchApplied = search;
      this.publish(found);
    }
    return this.trip;
  }

  private async search(userId: string, options: RequestOptions): Promise<CurrentTrip> {
    const ride = await this.findRide(userId, options);
    if (ride) {
      return { kind: 'riding', ride };
    }
    const { reservation, rideId } = await this.searchReservation(userId, options);
    if (reservation) {
      return { kind: 'reserved', reservation };
    }
    // La reserva ya es un viaje que el listado todavía no mostraba: por su id se encuentra seguro.
    const started = rideId ? await this.findRide(userId, { ...options, knownId: rideId }) : null;
    return started ? { kind: 'riding', ride: started } : noTrip();
  }

  findRide(userId: string, { knownId, signal }: FindOptions = {}): Promise<ActiveRide | null> {
    return findActive({
      knownId: knownId ?? (this.trip.kind === 'riding' ? this.trip.ride.rideId : undefined),
      page: (cursor) => this.deps.rides.list({ userId, statuses: ['ACTIVE'], cursor }, { signal }),
      idOf: (ride) => ride.rideId,
      byId: (id) => this.deps.rides.byId(id, { signal }),
      isActive: isActiveRide,
    });
  }

  async findReservation(userId: string, options: FindOptions = {}): Promise<ActiveReservation | null> {
    return (await this.searchReservation(userId, options)).reservation;
  }

  /** `rideId` es el viaje en que se convirtió alguna de las que ya no están activas. */
  private async searchReservation(userId: string, { knownId, signal }: FindOptions) {
    let rideId: string | null = null;
    const reservation = await findActive({
      knownId: knownId ?? (this.trip.kind === 'reserved' ? this.trip.reservation.reservationId : undefined),
      page: (cursor) => this.deps.reservations.list({ userId, statuses: ['ACTIVE'], cursor }, { signal }),
      idOf: (reservation) => reservation.reservationId,
      byId: async (id) => {
        const found = await this.deps.reservations.byId(id, { signal });
        rideId = found.rideId ?? rideId;
        return found;
      },
      isActive: (found): found is ActiveReservation => isActiveReservation(found) && !this.usedReservations.has(found.reservationId),
    });
    return { reservation, rideId };
  }

  /** Para un 409 `active-ride-exists`: reintenta unos segundos porque un viaje recién empezado tarda en listarse. */
  awaitRide(userId: string, options: FindOptions = {}): Promise<ActiveRide | null> {
    return retryUntilFound(() => this.findRide(userId, options), this.deps.scheduler, options.signal);
  }

  /** Lo mismo para un 409 `active-reservation-exists`. */
  awaitReservation(userId: string, options: FindOptions = {}): Promise<ActiveReservation | null> {
    return retryUntilFound(() => this.findReservation(userId, options), this.deps.scheduler, options.signal);
  }

  async cancel(reservationId: string, reason?: string, { signal }: RequestOptions = {}): Promise<CancelResult> {
    const invalid = reason === undefined ? null : cancellationReasonProblem(reason);
    if (invalid) {
      throw new UserFacingError(invalid);
    }
    try {
      const reservation = await this.deps.actions.run({ name: `cancel-reservation:${reservationId}`, data: { reason } }, (key) =>
        this.deps.reservations.cancel({ reservationId, reason }, key, { signal }),
      );
      this.forgetReservation(reservationId);
      return { kind: 'cancelled', reservation };
    } catch (error) {
      if (error instanceof ApiError && error.problem.kind === 'invalid-state-transition') {
        return { kind: 'no-longer-active', currentState: error.problem.currentState };
      }
      throw error;
    }
  }

  private publish(trip: CurrentTrip): void {
    this.trip = trip;
    if (trip.kind === 'riding' && trip.ride.reservationId) {
      this.usedReservations.add(trip.ride.reservationId);
    }
    this.listeners.forEach((listener) => listener(trip));
  }

  private forgetReservation(reservationId: string): void {
    if (this.trip.kind === 'reserved' && this.trip.reservation.reservationId === reservationId) {
      this.record(noTrip());
    }
  }
}
