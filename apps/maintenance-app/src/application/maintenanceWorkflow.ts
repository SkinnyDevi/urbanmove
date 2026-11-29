/** Casos de uso del técnico sobre las órdenes de mantenimiento: ver la bandeja, abrir una orden y avanzarla. */
import type { Page } from '../domain/fleet';
import {
  ACTIVE_MAINTENANCE_STATUSES,
  maintenanceActions,
  needsReason,
  needsZone,
  type MaintenanceAction,
  type MaintenanceOrder,
} from '../domain/maintenanceOrder';
import { ApiError } from './apiError';
import type { IdempotentActions } from './idempotentActions';
import type { MaintenanceOrders, NewMaintenanceOrder } from './ports';

export interface InboxFilter {
  zoneId?: string;
  onlyMine: boolean;
  cursor?: string;
}

export interface ActionInput {
  zoneId?: string;
  reason?: string;
}

export type OpenResult = { kind: 'created'; order: MaintenanceOrder } | { kind: 'already-open'; orderId: string };

export class MaintenanceWorkflow {
  constructor(
    private readonly orders: MaintenanceOrders,
    private readonly actions: IdempotentActions,
    private readonly technicianId: string,
  ) {}

  inbox(filter: InboxFilter): Promise<Page<MaintenanceOrder>> {
    return this.orders.list({
      statuses: ACTIVE_MAINTENANCE_STATUSES,
      zoneId: filter.zoneId || undefined,
      technicianId: filter.onlyMine ? this.technicianId : undefined,
      cursor: filter.cursor,
    });
  }

  async perform(order: MaintenanceOrder, action: MaintenanceAction, input: ActionInput = {}): Promise<MaintenanceOrder> {
    if (!maintenanceActions(order).includes(action)) {
      throw new Error(`La acción ${action} no se puede hacer en ${order.status}`);
    }
    const body = this.bodyFor(action, input);
    const operation = `${order.maintenanceOrderId}:${action}:${JSON.stringify(body ?? {})}`;
    return this.actions.run(operation, (key) => this.orders.act(order.maintenanceOrderId, action, body, key));
  }

  async open(order: NewMaintenanceOrder): Promise<OpenResult> {
    const operation = `open:${JSON.stringify(order)}`;
    try {
      return { kind: 'created', order: await this.actions.run(operation, (key) => this.orders.open(order, key)) };
    } catch (error) {
      if (error instanceof ApiError && error.type === '/problems/active-order-exists') {
        return { kind: 'already-open', orderId: String(error.extra.existingOrderId ?? '') };
      }
      throw error;
    }
  }

  private bodyFor(action: MaintenanceAction, input: ActionInput): object | undefined {
    if (needsZone(action)) {
      if (!input.zoneId) {
        throw new Error('Indica en qué zona dejas el vehículo');
      }
      return { zoneId: input.zoneId };
    }
    if (needsReason(action)) {
      const reason = input.reason?.trim() ?? '';
      if (reason.length === 0 || reason.length > 500) {
        throw new Error('Indica el motivo de la cancelación (1 a 500 caracteres)');
      }
      return { reason };
    }
    return undefined;
  }
}
