/** Capacidades del dispositivo detrás de los puertos: identificadores, esperas y ubicación. */
import { abandonable } from '../application/waiting';
import type { Cancel, DeviceLocator, RequestOptions, Scheduler } from '../application/ports/devicePorts';
import type { Location } from '../domain/fleet';

/** UUID v4; randomUUID solo existe en HTTPS o localhost, así que hay alternativa. */
export function uuidV4(cryptoApi: Crypto = globalThis.crypto): string {
  if (typeof cryptoApi.randomUUID === 'function') {
    return cryptoApi.randomUUID();
  }
  const bytes = cryptoApi.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

/** Con una espera mayor (unos 24 días), setTimeout desborda y salta de inmediato: se encadenan varias. */
const MAX_TIMEOUT_MS = 2_147_483_647;

export class BrowserScheduler implements Scheduler {
  after(ms: number, task: () => void): Cancel {
    const step = Math.min(ms, MAX_TIMEOUT_MS);
    let cancelNext: Cancel | null = null;
    const timer = setTimeout(() => {
      if (ms > step) {
        cancelNext = this.after(ms - step, task);
      } else {
        task();
      }
    }, step);
    return () => {
      clearTimeout(timer);
      cancelNext?.();
    };
  }
}

/**
 * Tope de toda la espera. El `timeout` de abajo solo cuenta desde que hay permiso: si nadie contesta al diálogo, el
 * navegador no avisa nunca. Descontados esos 8 s quedan 22 para leerlo y decidir; la ubicación es opcional y no merece más.
 */
const LOCATE_LIMIT_MS = 30_000;
const POSITION_OPTIONS: PositionOptions = { timeout: 8000, maximumAge: 60_000, enableHighAccuracy: false };
/** Cuatro decimales son unos 11 m: basta para encontrar un vehículo sin guardar la posición exacta de la persona. */
const PRECISION = 1e4;

export class BrowserLocator implements DeviceLocator {
  /** `undefined` cuando el navegador no ofrece ubicación, p. ej. en HTTP fuera de localhost. */
  constructor(
    private readonly geolocation: Pick<Geolocation, 'getCurrentPosition'> | undefined,
    private readonly scheduler: Scheduler,
  ) {}

  locate({ signal }: RequestOptions = {}): Promise<Location | null> {
    let cancelLimit: Cancel = () => undefined;
    const position = new Promise<Location | null>((resolve) => {
      if (!this.geolocation) {
        resolve(null);
        return;
      }
      cancelLimit = this.scheduler.after(LOCATE_LIMIT_MS, () => resolve(null));
      this.geolocation.getCurrentPosition(
        ({ coords }) => resolve({ lat: rounded(coords.latitude), lon: rounded(coords.longitude) }),
        () => resolve(null),
        POSITION_OPTIONS,
      );
    });
    return abandonable(position, signal).finally(() => cancelLimit());
  }
}

function rounded(degrees: number): number {
  return Math.round(degrees * PRECISION) / PRECISION;
}
