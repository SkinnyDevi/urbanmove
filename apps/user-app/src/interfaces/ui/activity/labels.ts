/** Textos en español del historial y las incidencias. */
import type { ActivityEventType } from '../../../domain/activity';
import type { IncidentStatus, IncidentType } from '../../../domain/incident';
import type { RideStatus } from '../../../domain/ride';

export const RIDE_STATUS: Record<RideStatus, string> = { ACTIVE: 'En curso', FINISHED: 'Terminado' };

export const INCIDENT_STATUS: Record<IncidentStatus, string> = {
  OPEN: 'Abierta',
  IN_PROGRESS: 'En curso',
  RESOLVED: 'Resuelta',
  REJECTED: 'Rechazada',
};

export const INCIDENT_TYPE: Record<IncidentType, string> = {
  BREAKDOWN: 'Avería',
  VANDALISM: 'Vandalismo',
  LOCK_ISSUE: 'Problema de bloqueo',
  MISSING_VEHICLE: 'Vehículo desaparecido',
};

interface ActivityText {
  title: string;
  /** Qué es para ese evento la zona que da history. */
  zone: string;
}

export const ACTIVITY: Record<ActivityEventType, ActivityText> = {
  VehicleReserved: { title: 'Vehículo reservado', zone: 'Zona' },
  ReservationCancelled: { title: 'Reserva cancelada', zone: 'Zona' },
  ReservationExpired: { title: 'Reserva caducada', zone: 'Zona' },
  RideStarted: { title: 'Viaje empezado', zone: 'Origen' },
  RideFinished: { title: 'Viaje terminado', zone: 'Destino' },
  VehiclePurchased: { title: 'Vehículo nuevo en la flota', zone: 'Zona' },
  VehicleBatteryLow: { title: 'Vehículo con la batería baja', zone: 'Zona' },
  VehicleWithdrawnForMaintenance: { title: 'Vehículo retirado para mantenimiento', zone: 'Zona' },
  VehicleReturnedToService: { title: 'Vehículo de vuelta en servicio', zone: 'Zona' },
  RelocationOrderCreated: { title: 'Traslado de vehículos pedido', zone: 'Destino' },
  RelocationOrderCompleted: { title: 'Traslado de vehículos completado', zone: 'Destino' },
  VehicleRetired: { title: 'Vehículo dado de baja de la flota', zone: 'Zona' },
};

/** Para un tipo que esta versión de la app todavía no conoce. */
export const OTHER_ACTIVITY: ActivityText = { title: 'Otra actividad', zone: 'Zona' };
