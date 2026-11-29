/** Tipos de la flota según los contratos OpenAPI de zones, telemetry y availability. */
export type VehicleType = 'BIKE' | 'SCOOTER';

export const MAINTENANCE_REASONS = ['LOW_BATTERY', 'BREAKDOWN', 'EXCESS_USAGE', 'INSPECTION', 'VANDALISM'] as const;
export type MaintenanceReason = (typeof MAINTENANCE_REASONS)[number];

export interface Page<T> {
  items: T[];
  nextCursor?: string | null;
}

export interface Zone {
  zoneId: string;
  name: string;
}

export interface VehicleTelemetry {
  vehicleId: string;
  vehicleType: VehicleType;
  zoneId: string;
  batteryLevel?: number | null;
  odometerKm: number;
  kmSinceService: number;
  ridesSinceService: number;
  batteryAlert: 'NORMAL' | 'LOW_REPORTED';
  lastReadingAt?: string | null;
  lastServiceAt?: string | null;
}

export interface VehicleAvailability {
  vehicleId: string;
  vehicleType: VehicleType;
  zoneId: string;
  status: string;
  reservable: boolean;
}

export type BatteryLevel = 'unknown' | 'critical' | 'low' | 'ok';

export function batteryLevel(vehicle: VehicleTelemetry, lowThreshold = 15): BatteryLevel {
  const level = vehicle.batteryLevel;
  if (level === null || level === undefined) {
    return 'unknown';
  }
  if (level < lowThreshold) {
    return 'critical';
  }
  return level < lowThreshold * 2 ? 'low' : 'ok';
}
