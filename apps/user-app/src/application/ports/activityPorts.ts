/** Puertos del historial y las incidencias: lo que la app necesita de history e incidents. */
import type { ActivityEvent, ActivityEventType } from '../../domain/activity';
import type { Page } from '../../domain/fleet';
import type { Incident, IncidentReport, IncidentStatus, IncidentType } from '../../domain/incident';
import type { RequestOptions } from './devicePorts';

export interface ActivityQuery {
  userId: string;
  eventType?: ActivityEventType;
  from?: string;
  to?: string;
  cursor?: string;
}

export interface ActivityReader {
  /**
   * History es una proyección asíncrona: lo que se acaba de hacer puede tardar unos segundos en aparecer. Quien todavía no ha
   * hecho nada tiene una página vacía, no un error.
   */
  ofUser(query: ActivityQuery, options?: RequestOptions): Promise<Page<ActivityEvent>>;
}

/** `userId` es obligatorio: sin él, un token que además tenga rol admin recibiría las incidencias de todo el mundo. */
export interface IncidentQuery {
  userId: string;
  statuses?: readonly IncidentStatus[];
  type?: IncidentType;
  cursor?: string;
}

export interface IncidentReader {
  byId(incidentId: string, options?: RequestOptions): Promise<Incident>;
  list(query: IncidentQuery, options?: RequestOptions): Promise<Page<Incident>>;
}

export interface IncidentReporter {
  report(report: IncidentReport, idempotencyKey: string, options?: RequestOptions): Promise<Incident>;
}
