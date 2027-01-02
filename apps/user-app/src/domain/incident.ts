/** Incidencia sobre un vehículo (incidents): datos del aviso y un tipo por estado del ciclo de vida. */
import type { Location, VehicleType } from './fleet';
import { textProblem } from './validation';

export const INCIDENT_TYPES = ['BREAKDOWN', 'VANDALISM', 'LOCK_ISSUE', 'MISSING_VEHICLE'] as const;
export type IncidentType = (typeof INCIDENT_TYPES)[number];

export interface IncidentReport {
  vehicleId: string;
  type: IncidentType;
  description: string;
  location?: Location;
}

export type MaintenanceRelayStatus = 'NOT_APPLICABLE' | 'PENDING' | 'LINKED' | 'FAILED';

interface IncidentDetails extends IncidentReport {
  incidentId: string;
  vehicleType: VehicleType;
  zoneId: string;
  userId: string;
  maintenanceOrderId: string | null;
  maintenanceRelayStatus: MaintenanceRelayStatus;
  maintenanceRelayAttempts: number;
  maintenanceRelayLastError: string | null;
  reportedAt: string;
}

type IncidentProgress =
  | { status: 'OPEN'; technicianId: null; startedAt: null; closedAt: null; resolution: null; rejectionReason: null }
  | { status: 'IN_PROGRESS'; technicianId: string; startedAt: string; closedAt: null; resolution: null; rejectionReason: null }
  | { status: 'RESOLVED'; technicianId: string; startedAt: string; closedAt: string; resolution: string; rejectionReason: null }
  | {
      /** Se puede rechazar sin haberla empezado: entonces no hay técnico ni fecha de inicio. */
      status: 'REJECTED';
      technicianId: string | null;
      startedAt: string | null;
      closedAt: string;
      resolution: null;
      rejectionReason: string;
    };

export type Incident = IncidentDetails & IncidentProgress;
export type IncidentStatus = Incident['status'];

const DESCRIPTION_LIMITS = { min: 1, max: 1000 };

export function descriptionProblem(description: string): string | null {
  return textProblem(description, DESCRIPTION_LIMITS);
}

export function isClosed(incident: Incident): boolean {
  return incident.status === 'RESOLVED' || incident.status === 'REJECTED';
}
