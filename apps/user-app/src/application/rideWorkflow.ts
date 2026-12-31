/** Viaje de la persona: empezarlo y terminarlo. */
import { isActiveRide } from '../domain/ride';
import { retryUntilFound } from './activeSearch';
import type { ActiveTrip, TripInProgress } from './activeTrip';
import { ApiError, CancelledError, isDoubtful, UserFacingError } from './apiError';
import type { IdempotentActions } from './idempotentActions';
import type { RequestOptions, Scheduler } from './ports/devicePorts';
import type { NewRide, RideEnd, RideReader, RideWriter } from './ports/tripPorts';
import type { ClaimOptions, ClaimResult, VehicleClaims } from './vehicleClaims';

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
