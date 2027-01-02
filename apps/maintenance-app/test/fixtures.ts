/** Datos de prueba: órdenes, tokens y un fetch falso para los tests. */
import type { MaintenanceOrder } from '../src/domain/maintenanceOrder';
import type { RelocationOrder } from '../src/domain/relocationOrder';
import type { Session } from '../src/domain/session';

export function maintenanceOrder(overrides: Partial<MaintenanceOrder> = {}): MaintenanceOrder {
  return {
    maintenanceOrderId: 'mnt-0001',
    vehicleId: 'veh-0001',
    vehicleType: 'SCOOTER',
    reason: 'LOW_BATTERY',
    zoneId: 'tafira',
    status: 'PENDING',
    technicianId: null,
    workPerformed: [],
    createdAt: '2026-11-29T10:00:00.000Z',
    ...overrides,
  };
}

export function relocationOrder(overrides: Partial<RelocationOrder> = {}): RelocationOrder {
  return {
    relocationOrderId: 'rel-0001',
    sourceZoneId: 'tafira',
    targetZoneId: 'triana',
    vehicleType: 'BIKE',
    quantity: 2,
    status: 'CREATED',
    assigneeId: null,
    createdAt: '2026-11-29T10:00:00.000Z',
    dueAt: '2026-11-29T11:00:00.000Z',
    ...overrides,
  };
}

export function technicianSession(overrides: Partial<Session> = {}): Session {
  return { token: 'the-token', technicianId: 'usr-tecnico-01', roles: ['maintenance'], expiresAt: null, ...overrides };
}

export function jwt(claims: Record<string, unknown>): string {
  const encode = (value: object) =>
    btoa(JSON.stringify(value)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  return `${encode({ alg: 'HS256', typ: 'JWT' })}.${encode(claims)}.firma`;
}

export interface Call {
  url: string;
  init: RequestInit;
}

export function fakeFetch(responses: Array<Response | Error>): { fetch: (url: string, init: RequestInit) => Promise<Response>; calls: Call[] } {
  const calls: Call[] = [];
  return {
    calls,
    fetch: async (url, init) => {
      calls.push({ url, init });
      const next = responses.shift();
      if (!next) {
        throw new Error('no more fake responses');
      }
      if (next instanceof Error) {
        throw next;
      }
      return next;
    },
  };
}

export function json(status: number, body: unknown, contentType = 'application/json'): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': contentType } });
}
