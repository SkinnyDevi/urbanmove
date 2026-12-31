/** Puertos: lo que la app necesita de cada servicio, sin saber nada de HTTP. */
import type { MaintenanceReason, Page, VehicleAvailability, VehicleTelemetry, VehicleType, Zone } from '../domain/fleet';
import type { MaintenanceAction, MaintenanceOrder, MaintenanceStatus } from '../domain/maintenanceOrder';
import type { RelocationAction, RelocationOrder, RelocationStatus } from '../domain/relocationOrder';

export interface MaintenanceQuery {
  statuses: readonly MaintenanceStatus[];
  zoneId?: string;
  technicianId?: string;
  cursor?: string;
}

export interface NewMaintenanceOrder {
  vehicleId: string;
  vehicleType: VehicleType;
  reason: MaintenanceReason;
  zoneId: string;
  notes?: string;
}

export interface MaintenanceOrders {
  list(query: MaintenanceQuery): Promise<Page<MaintenanceOrder>>;
  open(order: NewMaintenanceOrder, idempotencyKey: string): Promise<MaintenanceOrder>;
  act(orderId: string, action: MaintenanceAction, body: object | undefined, idempotencyKey: string): Promise<MaintenanceOrder>;
}

export interface RelocationQuery {
  statuses: readonly RelocationStatus[];
  assigneeId?: string;
  cursor?: string;
}

export interface RelocationOrders {
  list(query: RelocationQuery): Promise<Page<RelocationOrder>>;
  act(orderId: string, action: RelocationAction, body: object | undefined, idempotencyKey: string): Promise<RelocationOrder>;
}

export interface FleetTelemetry {
  byZone(zoneId: string, batteryBelow: number | undefined, cursor?: string): Promise<Page<VehicleTelemetry>>;
}

export interface FleetAvailability {
  available(zoneId: string, vehicleType: VehicleType): Promise<Page<VehicleAvailability>>;
}

export interface ZoneCatalog {
  all(): Promise<Zone[]>;
}

export interface Credentials {
  email: string;
  password: string;
}

export interface Authenticator {
  /** Devuelve el JWT de la cuenta. */
  logIn(credentials: Credentials): Promise<string>;
}

export interface TokenStore {
  load(): string | null;
  save(token: string): void;
  clear(): void;
}

export interface Timer {
  /** Devuelve la función que cancela la tarea. */
  schedule(task: () => void, ms: number): () => void;
}
