/** Adaptadores HTTP del historial y las incidencias: history e incidents detrás del proxy /api/<servicio>. */
import { ApiError } from '../application/apiError';
import type {
  ActivityQuery,
  ActivityReader,
  IncidentQuery,
  IncidentReader,
  IncidentReporter,
} from '../application/ports/activityPorts';
import type { RequestOptions } from '../application/ports/devicePorts';
import type { ActivityEvent } from '../domain/activity';
import type { Page } from '../domain/fleet';
import type { Incident, IncidentReport } from '../domain/incident';
import type { HttpClient } from './httpClient';

const PAGE_SIZE = 20;
const INCIDENTS = '/api/incidents/incidents';

export class HttpActivity implements ActivityReader {
  constructor(private readonly http: HttpClient) {}

  async ofUser({ userId, ...filters }: ActivityQuery, { signal }: RequestOptions = {}): Promise<Page<ActivityEvent>> {
    try {
      return await this.http.send<Page<ActivityEvent>>({
        method: 'GET',
        path: `/api/history/history/users/${encodeURIComponent(userId)}`,
        query: { ...filters, limit: PAGE_SIZE },
        signal,
      });
    } catch (error) {
      // El servicio no conoce a quien todavía no ha hecho nada: para la persona es un historial vacío, no un fallo.
      if (error instanceof ApiError && error.problem.kind === 'not-found') {
        return { items: [], nextCursor: null };
      }
      throw error;
    }
  }
}

export class HttpIncidents implements IncidentReader, IncidentReporter {
  constructor(private readonly http: HttpClient) {}

  byId(incidentId: string, { signal }: RequestOptions = {}): Promise<Incident> {
    return this.http.send({ method: 'GET', path: `${INCIDENTS}/${encodeURIComponent(incidentId)}`, signal });
  }

  list({ userId, statuses, type, cursor }: IncidentQuery, { signal }: RequestOptions = {}): Promise<Page<Incident>> {
    return this.http.send({
      method: 'GET',
      path: INCIDENTS,
      query: { userId, status: statuses, type, limit: PAGE_SIZE, cursor },
      signal,
    });
  }

  report(report: IncidentReport, idempotencyKey: string, { signal }: RequestOptions = {}): Promise<Incident> {
    return this.http.send({ method: 'POST', path: INCIDENTS, body: report, idempotencyKey, signal });
  }
}
