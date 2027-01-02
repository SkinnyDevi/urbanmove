/** Zonas, vehículos y página de resultados según los contratos OpenAPI de zones y availability. */
export const VEHICLE_TYPES = ['BIKE', 'SCOOTER'] as const;
export type VehicleType = (typeof VEHICLE_TYPES)[number];

/** Los 9 estados oficiales del vehículo (AGENTS.md 3.4); availability solo usa seis de ellos. */
export const VEHICLE_STATES = [
  'AVAILABLE',
  'RESERVED',
  'IN_USE',
  'LOW_BATTERY',
  'WITHDRAWN',
  'CHARGING',
  'REPAIRING',
  'READY_FOR_SERVICE',
  'RETIRED',
] as const;
export type VehicleState = (typeof VEHICLE_STATES)[number];

export type OperationalStatus = Exclude<VehicleState, 'CHARGING' | 'REPAIRING' | 'READY_FOR_SERVICE'>;

export interface Page<T> {
  items: T[];
  nextCursor?: string | null;
}

export interface Location {
  lat: number;
  lon: number;
}

export interface Zone {
  zoneId: string;
  name: string;
  center: Location;
  radiusMeters: number;
  capacity: number;
  parkingRestrictions?: string[];
}

export interface VehicleAvailability {
  vehicleId: string;
  vehicleType: VehicleType;
  zoneId: string;
  status: OperationalStatus;
  reservable: boolean;
  batteryLow?: boolean;
  updatedAt: string;
}
