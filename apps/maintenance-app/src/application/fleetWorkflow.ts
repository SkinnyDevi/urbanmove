/** Caso de uso: ver los vehículos de una zona ordenados por batería, la más baja primero. */
import type { Page, VehicleTelemetry, Zone } from '../domain/fleet';
import type { FleetTelemetry, ZoneCatalog } from './ports';

export class FleetWorkflow {
  private zonesCache: Promise<Zone[]> | null = null;

  constructor(
    private readonly zones: ZoneCatalog,
    private readonly telemetry: FleetTelemetry,
  ) {}

  allZones(): Promise<Zone[]> {
    if (!this.zonesCache) {
      this.zonesCache = this.zones.all().catch((error: unknown) => {
        this.zonesCache = null;
        throw error;
      });
    }
    return this.zonesCache;
  }

  vehicles(zoneId: string, batteryBelow: number | undefined, cursor?: string): Promise<Page<VehicleTelemetry>> {
    if (batteryBelow !== undefined && (!Number.isInteger(batteryBelow) || batteryBelow < 1 || batteryBelow > 101)) {
      throw new Error('El filtro de batería debe estar entre 1 y 101');
    }
    return this.telemetry.byZone(zoneId, batteryBelow, cursor);
  }
}
