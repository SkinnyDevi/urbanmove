/** Adaptadores HTTP de los puertos: rutas de cada servicio detrás del proxy /api/<servicio> (nginx o Vite). */
import type {
  Authenticator,
  Credentials,
  FleetAvailability,
  FleetTelemetry,
  MaintenanceOrders,
  MaintenanceQuery,
  NewMaintenanceOrder,
  RelocationOrders,
  RelocationQuery,
  ZoneCatalog,
} from '../application/ports';
import type { Page, VehicleAvailability, VehicleTelemetry, VehicleType, Zone } from '../domain/fleet';
import type { MaintenanceAction, MaintenanceOrder } from '../domain/maintenanceOrder';
import type { RelocationAction, RelocationOrder } from '../domain/relocationOrder';
import type { HttpClient } from './httpClient';

const PAGE_SIZE = 20;

export class HttpAuthenticator implements Authenticator {
  constructor(private readonly http: HttpClient) {}

  /** Sin Idempotency-Key: el contrato declara el login idempotente por naturaleza. */
  async logIn({ email, password }: Credentials): Promise<string> {
    const answer = await this.http.send<unknown>({ method: 'POST', path: '/api/identity/auth/login', body: { email, password } });
    if (typeof answer === 'object' && answer !== null && 'accessToken' in answer && typeof answer.accessToken === 'string') {
      return answer.accessToken;
    }
    throw new Error('The login response has no access token');
  }
}

export class HttpMaintenanceOrders implements MaintenanceOrders {
  constructor(private readonly http: HttpClient) {}

  list(query: MaintenanceQuery): Promise<Page<MaintenanceOrder>> {
    return this.http.send({
      method: 'GET',
      path: '/api/maintenance/maintenance-orders',
      query: {
        status: query.statuses.join(','),
        zoneId: query.zoneId,
        technicianId: query.technicianId,
        limit: PAGE_SIZE,
        cursor: query.cursor,
      },
    });
  }

  open(order: NewMaintenanceOrder, idempotencyKey: string): Promise<MaintenanceOrder> {
    return this.http.send({ method: 'POST', path: '/api/maintenance/maintenance-orders', body: order, idempotencyKey });
  }

  act(orderId: string, action: MaintenanceAction, body: object | undefined, idempotencyKey: string): Promise<MaintenanceOrder> {
    return this.http.send({
      method: 'POST',
      path: `/api/maintenance/maintenance-orders/${encodeURIComponent(orderId)}/${action}`,
      body,
      idempotencyKey,
    });
  }
}

export class HttpRelocationOrders implements RelocationOrders {
  constructor(private readonly http: HttpClient) {}

  list(query: RelocationQuery): Promise<Page<RelocationOrder>> {
    return this.http.send({
      method: 'GET',
      path: '/api/relocation/relocation-orders',
      query: { status: query.statuses.join(','), assigneeId: query.assigneeId, limit: PAGE_SIZE, cursor: query.cursor },
    });
  }

  act(orderId: string, action: RelocationAction, body: object | undefined, idempotencyKey: string): Promise<RelocationOrder> {
    return this.http.send({
      method: 'POST',
      path: `/api/relocation/relocation-orders/${encodeURIComponent(orderId)}/${action}`,
      body,
      idempotencyKey,
    });
  }
}

export class HttpFleetTelemetry implements FleetTelemetry {
  constructor(private readonly http: HttpClient) {}

  byZone(zoneId: string, batteryBelow: number | undefined, cursor?: string): Promise<Page<VehicleTelemetry>> {
    return this.http.send({
      method: 'GET',
      path: '/api/telemetry/telemetry/vehicles',
      query: { zoneId, batteryBelow, limit: PAGE_SIZE, cursor },
    });
  }
}

export class HttpFleetAvailability implements FleetAvailability {
  constructor(private readonly http: HttpClient) {}

  available(zoneId: string, vehicleType: VehicleType): Promise<Page<VehicleAvailability>> {
    return this.http.send({
      method: 'GET',
      path: '/api/availability/availability/vehicles',
      query: { zoneId, vehicleType, status: 'AVAILABLE', limit: 50 },
    });
  }
}

export class HttpZoneCatalog implements ZoneCatalog {
  constructor(private readonly http: HttpClient) {}

  async all(): Promise<Zone[]> {
    return (await this.http.send<Page<Zone>>({ method: 'GET', path: '/api/zones/zones' })).items;
  }
}
