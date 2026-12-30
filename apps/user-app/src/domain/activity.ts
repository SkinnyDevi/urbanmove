/** Actividad de una persona (history): eventos ya ocurridos con un payload libre que se lee a la defensiva. */
import type { Money } from './ride';

export type ActivityEventType =
  | 'VehiclePurchased'
  | 'VehicleReserved'
  | 'ReservationCancelled'
  | 'ReservationExpired'
  | 'RideStarted'
  | 'RideFinished'
  | 'VehicleBatteryLow'
  | 'VehicleWithdrawnForMaintenance'
  | 'VehicleReturnedToService'
  | 'RelocationOrderCreated'
  | 'RelocationOrderCompleted'
  | 'VehicleRetired';

export interface ActivityEvent {
  eventId: string;
  timestamp: string;
  source: string;
  eventType: ActivityEventType;
  schemaVersion: string;
  correlationId: string;
  vehicleId: string | null;
  userId: string | null;
  zoneId: string | null;
  recordedAt: string;
  payload: Readonly<Record<string, unknown>>;
}

/** Texto no vacío del payload, o null si falta o no es un texto. */
export function payloadText(event: ActivityEvent, field: string): string | null {
  const value = event.payload[field];
  return typeof value === 'string' && value !== '' ? value : null;
}

export function payloadNumber(event: ActivityEvent, field: string): number | null {
  const value = event.payload[field];
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

export function payloadMoney(event: ActivityEvent, field: string): Money | null {
  const value = event.payload[field];
  if (typeof value !== 'object' || value === null || !('amount' in value) || !('currency' in value)) {
    return null;
  }
  const { amount, currency } = value;
  return typeof amount === 'number' && Number.isFinite(amount) && currency === 'EUR' ? { amount, currency } : null;
}
