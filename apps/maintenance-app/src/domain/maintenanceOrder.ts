/** Orden de mantenimiento y qué acciones admite cada estado (la misma máquina de estados que el servicio maintenance). */
import type { MaintenanceReason, VehicleType } from './fleet';

export type MaintenanceStatus =
  | 'PENDING'
  | 'WITHDRAWN'
  | 'CHARGING'
  | 'REPAIRING'
  | 'READY_FOR_SERVICE'
  | 'RETURNED'
  | 'CANCELLED';

export const ACTIVE_MAINTENANCE_STATUSES: readonly MaintenanceStatus[] = [
  'PENDING',
  'WITHDRAWN',
  'CHARGING',
  'REPAIRING',
  'READY_FOR_SERVICE',
];

export type MaintenanceAction =
  | 'withdraw'
  | 'start-charging'
  | 'start-repair'
  | 'mark-ready'
  | 'return-to-service'
  | 'cancel';

export interface MaintenanceOrder {
  maintenanceOrderId: string;
  vehicleId: string;
  vehicleType: VehicleType;
  reason: MaintenanceReason;
  zoneId: string;
  status: MaintenanceStatus;
  technicianId?: string | null;
  workPerformed: string[];
  notes?: string | null;
  createdAt: string;
  withdrawnAt?: string | null;
  returnedAt?: string | null;
  returnZoneId?: string | null;
}

const TRANSITIONS: Record<MaintenanceStatus, readonly MaintenanceAction[]> = {
  PENDING: ['withdraw', 'cancel'],
  WITHDRAWN: ['start-charging', 'start-repair', 'mark-ready'],
  CHARGING: ['start-repair', 'mark-ready'],
  REPAIRING: ['start-charging', 'mark-ready'],
  READY_FOR_SERVICE: ['return-to-service'],
  RETURNED: [],
  CANCELLED: [],
};

export function maintenanceActions(order: MaintenanceOrder): readonly MaintenanceAction[] {
  return TRANSITIONS[order.status];
}

export function needsZone(action: MaintenanceAction): boolean {
  return action === 'return-to-service';
}

export function needsReason(action: MaintenanceAction): boolean {
  return action === 'cancel';
}

export function isAssignedTo(order: MaintenanceOrder, technicianId: string): boolean {
  return order.technicianId === technicianId;
}
