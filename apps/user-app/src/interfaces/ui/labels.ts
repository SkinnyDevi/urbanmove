/** Textos y formatos comunes a todas las pantallas: tipo de vehículo, fechas, tiempos y dinero. */
import type { VehicleType } from '../../domain/fleet';
import type { Money } from '../../domain/ride';

export const VEHICLE_TYPE: Record<VehicleType, string> = { BIKE: 'Bicicleta', SCOOTER: 'Patinete' };

export function vehicleName({ vehicleType, vehicleId }: { vehicleType: VehicleType; vehicleId: string }): string {
  return `${VEHICLE_TYPE[vehicleType]} ${vehicleId}`;
}

/** Fecha y hora locales, o un guion si no hay fecha. */
export function when(iso: string | null): string {
  const date = new Date(iso ?? NaN);
  if (Number.isNaN(date.getTime())) {
    return '—';
  }
  return date.toLocaleString('es-ES', { day: '2-digit', month: '2-digit', year: 'numeric', hour: '2-digit', minute: '2-digit' });
}

/** Cuenta atrás o cronómetro: `04:05`, o `1:04:05` a partir de una hora. */
export function stopwatch(totalSeconds: number): string {
  const { hours, minutes, seconds } = split(totalSeconds);
  const twoDigits = (value: number) => String(value).padStart(2, '0');
  return `${hours > 0 ? `${hours}:` : ''}${twoDigits(minutes)}:${twoDigits(seconds)}`;
}

/** Duración ya terminada: `45 s`, `22 min 30 s` o `1 h 5 min`. */
export function duration(totalSeconds: number): string {
  const { hours, minutes, seconds } = split(totalSeconds);
  if (hours > 0) {
    return `${hours} h ${minutes} min`;
  }
  return minutes > 0 ? `${minutes} min ${seconds} s` : `${seconds} s`;
}

export function money({ amount, currency }: Money): string {
  return amount.toLocaleString('es-ES', { style: 'currency', currency });
}

function split(totalSeconds: number): { hours: number; minutes: number; seconds: number } {
  const whole = Math.max(0, Math.floor(totalSeconds));
  return { hours: Math.floor(whole / 3600), minutes: Math.floor((whole % 3600) / 60), seconds: whole % 60 };
}
