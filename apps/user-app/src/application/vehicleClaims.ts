/** Ocupar un vehículo, con una reserva o un viaje, aunque se pierda la respuesta del servicio. */
import { vehicleOf, type ActiveTrip, type CurrentTrip, type TripInProgress } from './activeTrip';
import { ApiError, CancelledError, isDoubtful } from './apiError';
import { meets, type ExpectedTrip } from './expectedTrip';
import type { FleetWorkflow } from './fleetWorkflow';
import type { RequestOptions } from './ports/devicePorts';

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
  trips: Pick<ActiveTrip, 'record' | 'awaitRide' | 'awaitReservation'>;
  expected: Pick<ExpectedTrip, 'track' | 'isExpectedBy' | 'whereabouts'>;
  fleet: Pick<FleetWorkflow, 'markTaken'>;
}

/** Reservar un vehículo o empezar un viaje: nunca da por fallido lo que quizá se creó sin haberlo buscado antes. */
export class VehicleClaims {
  constructor(private readonly deps: ClaimDependencies) {}

  async claim(claim: Claim): Promise<ClaimResult> {
    try {
      return this.reached(await this.deps.expected.track(claim.userId, claim.goal, () => claim.send()));
    } catch (error) {
      if (error instanceof ApiError) {
        return this.afterFailure(error, claim);
      }
      throw error;
    }
  }

  private async afterFailure(error: ApiError, claim: Claim): Promise<ClaimResult> {
    const isExpected = this.deps.expected.isExpectedBy(claim.userId);
    if (isExpected) {
      claim.onDoubt?.();
    }
    const trip = await this.tripBehind(error, claim).catch(unknownUnlessCancelled);
    if (trip && meets(trip, claim.goal)) {
      return this.reached(trip);
    }
    const isTaken = error.problem.kind === 'vehicle-not-available';
    if (!trip && (isExpected || !isTaken)) {
      return { kind: 'unknown', error };
    }
    if (isTaken) {
      this.deps.fleet.markTaken(claim.vehicleId);
    }
    return { kind: 'refused', error };
  }

  /** Lo que hay de verdad detrás del error, `none` si no hay nada, o null si el servicio asegura que lo hay y no aparece. */
  private async tripBehind(error: ApiError, { userId, vehicleId, signal }: Claim): Promise<CurrentTrip | null> {
    const { trips, expected } = this.deps;
    const { problem } = error;
    if (isDoubtful(error)) {
      return expected.whereabouts(userId, { signal });
    }
    switch (problem.kind) {
      case 'active-ride-exists': {
        const ride = await trips.awaitRide(userId, { knownId: problem.existingRideId, signal });
        return ride && { kind: 'riding', ride };
      }
      case 'active-reservation-exists': {
        const reservation = await trips.awaitReservation(userId, { knownId: problem.existingReservationId, signal });
        return reservation && { kind: 'reserved', reservation };
      }
      case 'vehicle-not-available':
      case 'invalid-state-transition': {
        // Un primer intento sin respuesta pudo ocupar el vehículo, y entonces quien lo tiene es esta misma persona.
        const trip = await expected.whereabouts(userId, { signal });
        return vehicleOf(trip) === vehicleId ? trip : { kind: 'none' };
      }
      default:
        return { kind: 'none' };
    }
  }

  private reached(trip: TripInProgress): ClaimResult {
    this.deps.trips.record(trip);
    return { kind: 'trip', trip };
  }
}

function unknownUnlessCancelled(error: unknown): null {
  if (error instanceof CancelledError) {
    throw error;
  }
  return null;
}
