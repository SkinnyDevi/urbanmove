/** Datos válidos según los contratos OpenAPI, comunes a todos los tests; test/contract comprueba que lo son. */
import type { ActivityEvent } from '../src/domain/activity';
import type { ActiveAccount, LoginResult } from '../src/domain/account';
import type { Page, VehicleAvailability, Zone } from '../src/domain/fleet';
import type { Incident } from '../src/domain/incident';
import type { Profile } from '../src/domain/profile';
import type {
  ActiveReservation,
  CancelledReservation,
  ConvertedReservation,
  ExpiredReservation,
} from '../src/domain/reservation';
import type { ActiveRide, FinishedRide } from '../src/domain/ride';

export const NOW = new Date('2026-12-01T09:00:00.000Z');
export const USER_ID = 'usr-0007';
export const CORRELATION_ID = '7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01';

export function zone(overrides: Partial<Zone> = {}): Zone {
  return {
    zoneId: 'tafira',
    name: 'Campus de Tafira (ULPGC)',
    center: { lat: 28.0725, lon: -15.4514 },
    radiusMeters: 600,
    capacity: 40,
    parkingRestrictions: ['Solo en aparcabicis'],
    ...overrides,
  };
}

export function vehicle(overrides: Partial<VehicleAvailability> = {}): VehicleAvailability {
  return {
    vehicleId: 'veh-0042',
    vehicleType: 'SCOOTER',
    zoneId: 'tafira',
    status: 'AVAILABLE',
    reservable: true,
    batteryLow: false,
    updatedAt: '2026-12-01T08:50:00.000Z',
    ...overrides,
  };
}

const RESERVATION = {
  reservationId: 'res-0123',
  vehicleId: 'veh-0042',
  vehicleType: 'SCOOTER',
  userId: USER_ID,
  zoneId: 'tafira',
  reservedAt: '2026-12-01T08:55:00.000Z',
  expiresAt: '2026-12-01T09:10:00.000Z',
  cancelledAt: null,
  cancellationReason: null,
  expiredAt: null,
  convertedAt: null,
  rideId: null,
} as const;

export function activeReservation(overrides: Partial<ActiveReservation> = {}): ActiveReservation {
  return { ...RESERVATION, status: 'ACTIVE', ...overrides };
}

export function cancelledReservation(overrides: Partial<CancelledReservation> = {}): CancelledReservation {
  return {
    ...RESERVATION,
    status: 'CANCELLED',
    cancelledAt: '2026-12-01T08:59:00.000Z',
    cancellationReason: 'He cambiado de planes',
    ...overrides,
  };
}

export function expiredReservation(overrides: Partial<ExpiredReservation> = {}): ExpiredReservation {
  return { ...RESERVATION, status: 'EXPIRED', expiredAt: RESERVATION.expiresAt, ...overrides };
}

export function convertedReservation(overrides: Partial<ConvertedReservation> = {}): ConvertedReservation {
  return { ...RESERVATION, status: 'CONVERTED', convertedAt: '2026-12-01T09:00:00.000Z', rideId: 'ride-0456', ...overrides };
}

const RIDE = {
  rideId: 'ride-0456',
  vehicleId: 'veh-0042',
  vehicleType: 'SCOOTER',
  userId: USER_ID,
  reservationId: 'res-0123',
  originZoneId: 'tafira',
  startedAt: '2026-12-01T08:40:00.000Z',
} as const;

export function activeRide(overrides: Partial<ActiveRide> = {}): ActiveRide {
  return {
    ...RIDE,
    status: 'ACTIVE',
    destinationZoneId: null,
    finishedAt: null,
    durationSeconds: null,
    distanceKm: null,
    ...overrides,
  };
}

export function finishedRide(overrides: Partial<FinishedRide> = {}): FinishedRide {
  return {
    ...RIDE,
    status: 'FINISHED',
    destinationZoneId: 'mesa-y-lopez',
    finishedAt: '2026-12-01T09:02:30.000Z',
    durationSeconds: 1350,
    distanceKm: 6.4,
    preliminaryCost: { amount: 4.91, currency: 'EUR' },
    ...overrides,
  };
}

export function account(overrides: Partial<ActiveAccount> = {}): ActiveAccount {
  return {
    userId: USER_ID,
    email: 'laura@example.com',
    roles: ['user'],
    status: 'ACTIVE',
    createdAt: '2026-11-15T08:55:00.000Z',
    updatedAt: '2026-11-15T08:55:00.000Z',
    deletedAt: null,
    ...overrides,
  };
}

export function loginResult(overrides: Partial<LoginResult> = {}): LoginResult {
  return { accessToken: jwt(), tokenType: 'Bearer', expiresIn: 28800, user: account(), ...overrides };
}

export function profile(overrides: Partial<Profile> = {}): Profile {
  return {
    userId: USER_ID,
    email: 'laura@example.com',
    fullName: 'Laura Santana',
    phone: '+34 612 345 678',
    preferredVehicleType: 'SCOOTER',
    homeZoneId: 'tafira',
    notificationsEnabled: true,
    status: 'ACTIVE',
    version: 2,
    createdAt: '2026-11-15T08:55:01.000Z',
    updatedAt: '2026-11-15T09:10:00.000Z',
    deletedAt: null,
    ...overrides,
  };
}

const INCIDENT = {
  incidentId: 'inc-0089',
  vehicleId: 'veh-0042',
  vehicleType: 'SCOOTER',
  zoneId: 'tafira',
  userId: USER_ID,
  type: 'BREAKDOWN',
  description: 'El cable del freno trasero está suelto.',
  location: { lat: 28.0725, lon: -15.4514 },
  maintenanceOrderId: null,
  maintenanceRelayStatus: 'PENDING',
  maintenanceRelayAttempts: 0,
  maintenanceRelayLastError: null,
  reportedAt: '2026-12-01T08:30:00.000Z',
} as const;

/** Una incidencia de ejemplo por cada estado. */
export const incidents = {
  open: (): Incident => ({
    ...INCIDENT,
    status: 'OPEN',
    technicianId: null,
    startedAt: null,
    closedAt: null,
    resolution: null,
    rejectionReason: null,
  }),
  inProgress: (): Incident => ({
    ...INCIDENT,
    status: 'IN_PROGRESS',
    technicianId: 'usr-0102',
    startedAt: '2026-12-01T08:45:00.000Z',
    closedAt: null,
    resolution: null,
    rejectionReason: null,
  }),
  resolved: (): Incident => ({
    ...INCIDENT,
    status: 'RESOLVED',
    technicianId: 'usr-0102',
    startedAt: '2026-12-01T08:45:00.000Z',
    closedAt: '2026-12-01T08:58:00.000Z',
    resolution: 'Cable del freno sustituido.',
    rejectionReason: null,
  }),
  rejected: (): Incident => ({
    ...INCIDENT,
    status: 'REJECTED',
    technicianId: null,
    startedAt: null,
    closedAt: '2026-12-01T08:58:00.000Z',
    resolution: null,
    rejectionReason: 'Aviso duplicado.',
  }),
};

export function activityEvent(overrides: Partial<ActivityEvent> = {}): ActivityEvent {
  return {
    eventId: 'c1f0a7de-5b1c-4a0e-8b57-0d3f6a1e2b3c',
    timestamp: '2026-12-01T09:02:30.000Z',
    source: 'urbanmove.rides',
    eventType: 'RideFinished',
    schemaVersion: '1.0.0',
    correlationId: CORRELATION_ID,
    vehicleId: 'veh-0042',
    userId: USER_ID,
    zoneId: 'mesa-y-lopez',
    recordedAt: '2026-12-01T09:02:31.000Z',
    payload: { rideId: 'ride-0456', durationSeconds: 1350, preliminaryCost: { amount: 4.91, currency: 'EUR' } },
    ...overrides,
  };
}

export function page<T>(items: T[], nextCursor: string | null = null): Page<T> {
  return { items, nextCursor };
}

/** Cuerpo RFC 7807 como los de los servicios: `slug` es el final del type y el detalle va en inglés. */
export function problemBody(status: number, slug: string, extra: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    type: `/problems/${slug}`,
    title: 'Some title',
    status,
    detail: 'Some technical detail in English.',
    instance: '/somewhere',
    correlationId: CORRELATION_ID,
    ...extra,
  };
}

/** JWT con formato válido y firma inventada; por defecto, de una persona usuaria y con 8 horas de vida desde NOW. */
export function jwt(claims: Record<string, unknown> = {}): string {
  const encode = (value: object) =>
    btoa(JSON.stringify(value)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  const iat = NOW.getTime() / 1000;
  return `${encode({ alg: 'HS256', typ: 'JWT' })}.${encode({ sub: USER_ID, roles: ['user'], iat, exp: iat + 28_800, ...claims })}.firma`;
}
