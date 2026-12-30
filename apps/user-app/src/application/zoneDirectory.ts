/** Catálogo de zonas en memoria: se pide una vez para toda la app y se vuelve a pedir solo si falló. */
import type { Zone } from '../domain/fleet';
import type { RequestOptions } from './ports/devicePorts';
import type { ZoneCatalog } from './ports/tripPorts';
import { abandonable } from './waiting';

export class ZoneDirectory {
  private loading: Promise<Zone[]> | null = null;

  constructor(private readonly catalog: ZoneCatalog) {}

  /** La señal hace que quien llama deje de esperar, sin cancelar la petición que comparten las demás pantallas. */
  all({ signal }: RequestOptions = {}): Promise<Zone[]> {
    this.loading ??= this.catalog.all().catch((error: unknown) => {
      this.loading = null;
      throw error;
    });
    return abandonable(this.loading, signal);
  }
}

/** Nombre de la zona, o su identificador si ya no está en el catálogo. */
export function zoneName(zones: readonly Zone[], zoneId: string): string {
  return zones.find((zone) => zone.zoneId === zoneId)?.name ?? zoneId;
}
