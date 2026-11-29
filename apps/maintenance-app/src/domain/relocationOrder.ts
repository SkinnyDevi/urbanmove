/** Orden de recolocación y qué puede hacer con ella un técnico concreto (las reglas del servicio relocation). */
import type { VehicleType } from './fleet';

export type RelocationStatus = 'CREATED' | 'ASSIGNED' | 'IN_PROGRESS' | 'COMPLETED' | 'CANCELLED';

export const ACTIVE_RELOCATION_STATUSES: readonly RelocationStatus[] = ['CREATED', 'ASSIGNED', 'IN_PROGRESS'];

export type RelocationAction = 'assign' | 'start' | 'complete';

export interface RelocationOrder {
  relocationOrderId: string;
  sourceZoneId: string;
  targetZoneId: string;
  vehicleType: VehicleType;
  quantity: number;
  status: RelocationStatus;
  assigneeId?: string | null;
  vehicleIds?: string[];
  createdAt: string;
  dueAt: string;
  completedAt?: string | null;
  delaySeconds?: number | null;
}

export function relocationActions(order: RelocationOrder, technicianId: string): readonly RelocationAction[] {
  const mine = order.assigneeId === technicianId;
  switch (order.status) {
    case 'CREATED':
      return ['assign'];
    case 'ASSIGNED':
      return mine ? ['start'] : [];
    case 'IN_PROGRESS':
      return mine ? ['complete'] : [];
    default:
      return [];
  }
}

export function isOverdue(order: RelocationOrder, now: Date): boolean {
  return ACTIVE_RELOCATION_STATUSES.includes(order.status) && new Date(order.dueAt).getTime() < now.getTime();
}

export function validMovedVehicles(order: RelocationOrder, selected: readonly string[]): string | null {
  if (selected.length === 0) {
    return 'Elige al menos un vehículo';
  }
  if (new Set(selected).size !== selected.length) {
    return 'Hay vehículos repetidos';
  }
  if (selected.length > order.quantity) {
    return `Como máximo ${order.quantity} vehículos`;
  }
  return null;
}
