/** Vehículos libres, sin los que ya se sabe que no lo están, y cómo se ocupa uno, aunque se pierda la respuesta del servicio. */
import type { Page, VehicleAvailability } from '../domain/fleet';
import type { ActiveTrip, CurrentTrip } from './activeTrip';
import { ApiError, CancelledError } from './apiError';
import type { Clock, RequestOptions } from './ports/devicePorts';
import type { AvailableVehicles, VehicleQuery } from './ports/tripPorts';
import type { ExpectedTrip } from './rideWorkflow';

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

/** Bastante más de lo que tarda availability en enterarse por el bus, reenvíos incluidos. */
const TAKEN_MEMORY_MS = 120_000;

interface Taken {
  /** Desde cuándo está ocupado, en hora del servidor. */
  since: number;
  notedAt: number;
}

export interface FleetDependencies {
  vehicles: AvailableVehicles;
  trips: Pick<ActiveTrip, 'known' | 'subscribe'>;
  clock: Clock;
}

export class FleetWorkflow {
  private readonly taken = new Map<string, Taken>();

  constructor(private readonly deps: FleetDependencies) {
    deps.trips.subscribe((trip) => this.noteTrip(trip));
  }

  async search(query: VehicleQuery, options: RequestOptions = {}): Promise<Page<VehicleAvailability>> {
    const found = await this.deps.vehicles.search(query, options);
    return { ...found, items: found.items.filter((vehicle) => !this.isTaken(vehicle)) };
  }

  markTaken(vehicleId: string, since: number = this.now()): void {
    // Un trayecto que se descubre tarde no borra algo más reciente que ya se sabía.
    const latest = Math.max(since, this.taken.get(vehicleId)?.since ?? since);
    this.taken.set(vehicleId, { since: latest, notedAt: this.now() });
  }

  private noteTrip(trip: CurrentTrip): void {
    if (trip.kind === 'riding') {
      this.markTaken(trip.ride.vehicleId, Date.parse(trip.ride.startedAt));
    } else if (trip.kind === 'reserved') {
      this.markTaken(trip.reservation.vehicleId, Date.parse(trip.reservation.reservedAt));
    }
  }

  /**
   * El vehículo del trayecto en marcha está siempre ocupado. Los demás, solo mientras availability no haya aplicado nada
   * posterior: `updatedAt` es la hora de su último evento, así que uno más reciente significa que de verdad ha vuelto a
   * quedar libre. El tope de tiempo es por si ese evento fue anterior al rechazo: nada queda oculto para siempre.
   */
  private isTaken({ vehicleId, updatedAt }: VehicleAvailability): boolean {
    if (vehicleId === vehicleOf(this.deps.trips.known())) {
      return true;
    }
    const taken = this.taken.get(vehicleId);
    return taken !== undefined && this.now() - taken.notedAt < TAKEN_MEMORY_MS && Date.parse(updatedAt) <= taken.since;
  }

  private now(): number {
    return this.deps.clock.now().getTime();
  }
}

export interface ClaimOptions extends RequestOptions {
  /** La respuesta se ha perdido y se está comprobando si se creó: puede tardar, y hay que decirlo. */
  onDoubt?: () => void;
}

export interface Claim extends ClaimOptions {
  userId: string;
  vehicleId: string;
  goal: TripInProgress['kind'];
  send(): Promise<TripInProgress>;
}

export type ClaimResult =
  /** Lo pedido o, si ya había otro trayecto en marcha, ese. */
  | { kind: 'trip'; trip: TripInProgress }
  | { kind: 'refused'; error: ApiError }
  /** Hay o puede haber un trayecto en marcha que no se ha podido encontrar. */
  | { kind: 'unknown'; error: ApiError };

export interface ClaimDependencies {
  trips: Pick<ActiveTrip, 'current' | 'record' | 'awaitRide' | 'awaitReservation'>;
  expected: Pick<ExpectedTrip, 'expect' | 'failed' | 'settle' | 'whereabouts'>;
  fleet: Pick<FleetWorkflow, 'markTaken'>;
}

/** La operación pudo aplicarse, aunque no se sepa: no hubo respuesta clara o chocó con otra a la vez, quizá con ella misma. */
export function isDoubtful(error: unknown): error is ApiError {
  return error instanceof ApiError && (error.isTransient() || error.problem.kind === 'concurrent-update');
}

/** Reservar un vehículo o empezar un viaje: nunca da por fallido lo que quizá se creó sin haberlo buscado antes. */
export class VehicleClaims {
  constructor(private readonly deps: ClaimDependencies) {}

  async claim(claim: Claim): Promise<ClaimResult> {
    this.deps.expected.expect(claim.userId, claim.goal);
    try {
      return this.reached(await claim.send());
    } catch (error) {
      this.deps.expected.failed(error);
      if (error instanceof ApiError) {
        return this.afterFailure(error, claim);
      }
      throw error;
    }
  }

  private async afterFailure(error: ApiError, claim: Claim): Promise<ClaimResult> {
    const { kind } = error.problem;
    try {
      const trip = await this.tripBehind(error, claim);
      if (meets(trip, claim.goal)) {
        return this.reached(trip);
      }
    } catch (searchError) {
      if (searchError instanceof CancelledError) {
        throw searchError;
      }
      if (kind !== 'vehicle-not-available') {
        return { kind: 'unknown', error };
      }
    }
    if (kind === 'vehicle-not-available') {
      this.deps.fleet.markTaken(claim.vehicleId);
    }
    return { kind: 'refused', error };
  }

  /** Lo que hay de verdad detrás del error, o `none`. Si el servicio asegura que hay algo y no se encuentra, lanza ese error. */
  private async tripBehind(error: ApiError, claim: Claim): Promise<CurrentTrip> {
    const { userId, vehicleId, signal } = claim;
    const { problem } = error;
    const { trips } = this.deps;
    if (isDoubtful(error)) {
      claim.onDoubt?.();
      return this.deps.expected.whereabouts(userId, { signal });
    }
    if (problem.kind === 'active-ride-exists') {
      const ride = await trips.awaitRide(userId, { knownId: problem.existingRideId, signal });
      return ride ? { kind: 'riding', ride } : fail(error);
    }
    if (problem.kind === 'active-reservation-exists') {
      const reservation = await trips.awaitReservation(userId, { knownId: problem.existingReservationId, signal });
      return reservation ? { kind: 'reserved', reservation } : fail(error);
    }
    if (problem.kind === 'vehicle-not-available' || problem.kind === 'invalid-state-transition') {
      // Un primer intento sin respuesta pudo ocupar el vehículo, y entonces quien lo tiene es esta misma persona.
      const trip = await trips.current(userId, { signal });
      return vehicleOf(trip) === vehicleId ? trip : { kind: 'none' };
    }
    return { kind: 'none' };
  }

  private reached(trip: TripInProgress): ClaimResult {
    this.deps.expected.settle();
    this.deps.trips.record(trip);
    return { kind: 'trip', trip };
  }
}

/** Quien quería reservar se da por servido con un viaje; quien pidió un viaje no, si solo aparece su reserva. */
export function meets(trip: CurrentTrip, goal: TripInProgress['kind']): trip is TripInProgress {
  return goal === 'riding' ? trip.kind === 'riding' : trip.kind !== 'none';
}

function fail(error: ApiError): never {
  throw error;
}
