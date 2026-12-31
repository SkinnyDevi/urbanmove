/** Vehículos libres, sin los que ya se sabe que no lo están. */
import type { Page, VehicleAvailability } from '../domain/fleet';
import { vehicleOf, type ActiveTrip, type CurrentTrip } from './activeTrip';
import type { Clock, RequestOptions } from './ports/devicePorts';
import type { AvailableVehicles, VehicleQuery } from './ports/tripPorts';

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
