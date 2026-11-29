/** Casos de uso del técnico sobre las órdenes de recolocación: cogerlas, empezarlas y completarlas con los vehículos movidos. */
import type { Page, VehicleAvailability } from '../domain/fleet';
import {
  ACTIVE_RELOCATION_STATUSES,
  relocationActions,
  validMovedVehicles,
  type RelocationAction,
  type RelocationOrder,
} from '../domain/relocationOrder';
import type { IdempotentActions } from './idempotentActions';
import type { FleetAvailability, RelocationOrders } from './ports';

export class RelocationWorkflow {
  constructor(
    private readonly orders: RelocationOrders,
    private readonly availability: FleetAvailability,
    private readonly actions: IdempotentActions,
    readonly technicianId: string,
  ) {}

  inbox(onlyMine: boolean, cursor?: string): Promise<Page<RelocationOrder>> {
    return this.orders.list({
      statuses: ACTIVE_RELOCATION_STATUSES,
      assigneeId: onlyMine ? this.technicianId : undefined,
      cursor,
    });
  }

  actionsFor(order: RelocationOrder): readonly RelocationAction[] {
    return relocationActions(order, this.technicianId);
  }

  async candidates(order: RelocationOrder): Promise<VehicleAvailability[]> {
    return (await this.availability.available(order.sourceZoneId, order.vehicleType)).items;
  }

  async perform(order: RelocationOrder, action: RelocationAction, vehicleIds: readonly string[] = []): Promise<RelocationOrder> {
    if (!this.actionsFor(order).includes(action)) {
      throw new Error(`La acción ${action} no se puede hacer en ${order.status}`);
    }
    let body: object | undefined;
    if (action === 'complete') {
      const problem = validMovedVehicles(order, vehicleIds);
      if (problem) {
        throw new Error(problem);
      }
      body = { vehicleIds: [...vehicleIds] };
    }
    const operation = `${order.relocationOrderId}:${action}:${JSON.stringify(body ?? {})}`;
    return this.actions.run(operation, (key) => this.orders.act(order.relocationOrderId, action, body, key));
  }
}
