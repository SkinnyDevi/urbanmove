/** Textos en español para estados, acciones y motivos, y formato de fechas. */
import type { MaintenanceReason } from '../../domain/fleet';
import type { MaintenanceAction, MaintenanceStatus } from '../../domain/maintenanceOrder';
import type { RelocationAction, RelocationStatus } from '../../domain/relocationOrder';

export const MAINTENANCE_STATUS: Record<MaintenanceStatus, string> = {
  PENDING: 'Pendiente',
  WITHDRAWN: 'Retirado',
  CHARGING: 'Cargando',
  REPAIRING: 'En reparación',
  READY_FOR_SERVICE: 'Listo',
  RETURNED: 'Devuelto',
  CANCELLED: 'Cancelada',
};

export const MAINTENANCE_ACTION: Record<MaintenanceAction, string> = {
  withdraw: 'Retirar de la calle',
  'start-charging': 'Empezar carga',
  'start-repair': 'Empezar reparación',
  'mark-ready': 'Marcar listo',
  'return-to-service': 'Devolver al servicio',
  cancel: 'Cancelar orden',
};

export const REASON: Record<MaintenanceReason, string> = {
  LOW_BATTERY: 'Batería baja',
  BREAKDOWN: 'Avería',
  EXCESS_USAGE: 'Uso excesivo',
  INSPECTION: 'Revisión',
  VANDALISM: 'Vandalismo',
};

export const RELOCATION_STATUS: Record<RelocationStatus, string> = {
  CREATED: 'Sin asignar',
  ASSIGNED: 'Asignada',
  IN_PROGRESS: 'En curso',
  COMPLETED: 'Completada',
  CANCELLED: 'Cancelada',
};

export const RELOCATION_ACTION: Record<RelocationAction, string> = {
  assign: 'Me la quedo',
  start: 'Empezar',
  complete: 'Completar',
};

export const VEHICLE_TYPE: Record<string, string> = { BIKE: 'Bici', SCOOTER: 'Patinete' };

export function when(iso: string | null | undefined): string {
  if (!iso) {
    return '—';
  }
  return new Date(iso).toLocaleString('es-ES', { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' });
}
