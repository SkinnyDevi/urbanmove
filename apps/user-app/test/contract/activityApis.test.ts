/** Lo que envían de verdad los adaptadores del historial y las incidencias cumple los contratos de history e incidents. */
import { describe, expect, it } from 'vitest';
import type { ActivityEventType } from '../../src/domain/activity';
import type { IncidentReport } from '../../src/domain/incident';
import { HttpActivity, HttpIncidents } from '../../src/infrastructure/activityApis';
import { headersOf, httpClient, json, problem, type Call } from '../doubles';
import { activityEvent, incidents, page, problemBody, USER_ID } from '../fixtures';
import { expectRequest, expectResponse } from './openapi';

const KEY = '3b241101-e2bb-4255-8caf-4136c566a962';

/** Ejecuta el adaptador contra una respuesta válida y comprueba la petición; devuelve lo que entiende y lo que envió. */
async function exchange<Api, T>(
  Adapter: new (http: ReturnType<typeof httpClient>['http']) => Api,
  use: (api: Api) => Promise<T>,
  [service, operationId, status]: [string, string, number],
  body: unknown,
): Promise<{ result: T; call: Call }> {
  expectResponse(service, operationId, status, body);
  const { http, calls } = httpClient([json(status, body)]);
  const result = await use(new Adapter(http));
  expect(calls).toHaveLength(1);
  expectRequest(calls[0], operationId);
  return { result, call: calls[0] };
}

describe('history', () => {
  const body = { ...page([activityEvent()], 'next'), userId: USER_ID };

  it('lists the activity of the user, page by page', async () => {
    const { result, call } = await exchange(
      HttpActivity,
      (api) => api.ofUser({ userId: USER_ID, cursor: 'abc' }),
      ['history', 'getUserHistory', 200],
      body,
    );

    expect(result).toEqual(body);
    expect(call.url).toBe('/api/history/history/users/usr-0007?cursor=abc&limit=20');
  });

  it('filters by type and dates', async () => {
    const query = { userId: USER_ID, eventType: 'RideFinished' as ActivityEventType, from: '2026-12-01T00:00:00Z', to: '2026-12-02T00:00:00Z' };
    const { call } = await exchange(HttpActivity, (api) => api.ofUser(query), ['history', 'getUserHistory', 200], body);

    expect(new URL(call.url, 'http://app.invalid').searchParams.get('eventType')).toBe('RideFinished');
  });

  it('may answer that it does not know the user', async () => {
    expectResponse('history', 'getUserHistory', 404, problemBody(404, 'not-found'));
    const { http, calls } = httpClient([problem(404, 'not-found')]);

    await new HttpActivity(http).ofUser({ userId: USER_ID });

    expectRequest(calls[0], 'getUserHistory');
  });
});

describe('incidents', () => {
  it('reads one', async () => {
    const { result } = await exchange(HttpIncidents, (api) => api.byId('inc-0089'), ['incidents', 'getIncident', 200], incidents.rejected());

    expect(result).toEqual(incidents.rejected());
  });

  it('lists those of the user, with or without filters', async () => {
    const operation: [string, string, number] = ['incidents', 'listIncidents', 200];
    const body = page([incidents.open(), incidents.inProgress()]);
    const query = { userId: USER_ID, statuses: ['OPEN', 'IN_PROGRESS'] as const, type: 'BREAKDOWN' as const, cursor: 'abc' };

    const filtered = await exchange(HttpIncidents, (api) => api.list(query), operation, body);
    const all = await exchange(HttpIncidents, (api) => api.list({ userId: USER_ID, statuses: [] }), operation, body);

    expect(filtered.call.url).toBe(
      '/api/incidents/incidents?userId=usr-0007&status=OPEN%2CIN_PROGRESS&type=BREAKDOWN&limit=20&cursor=abc',
    );
    expect(all.call.url).toBe('/api/incidents/incidents?userId=usr-0007&limit=20');
  });

  const report: IncidentReport = { vehicleId: 'veh-0042', type: 'BREAKDOWN', description: 'No frena.' };

  it.each<[string, IncidentReport]>([
    ['with a location', { ...report, location: { lat: 28.0725, lon: -15.4514 } }],
    ['without it', { ...report, location: undefined }],
  ])('reports one %s', async (_name, sent) => {
    const { result, call } = await exchange(
      HttpIncidents,
      (api) => api.report(sent, KEY),
      ['incidents', 'reportIncident', 201],
      incidents.open(),
    );

    expect(result).toEqual(incidents.open());
    expect(headersOf(call)['Idempotency-Key']).toBe(KEY);
  });
});

describe('answers that the screens explain', () => {
  it.each<[string, string, number, string]>([
    ['rides', 'getRide', 404, 'not-found'],
    ['rides', 'getRide', 403, 'forbidden'],
    ['incidents', 'getIncident', 404, 'not-found'],
    ['incidents', 'getIncident', 403, 'forbidden'],
    ['incidents', 'reportIncident', 404, 'not-found'],
    ['incidents', 'reportIncident', 400, 'validation'],
    ['incidents', 'reportIncident', 409, 'idempotency-key-reused'],
    ['incidents', 'reportIncident', 503, 'dependency-unavailable'],
  ])('%s %s %i %s', (service, operationId, status, slug) => {
    const extra = slug === 'validation' ? { errors: [{ field: 'location.lat', message: 'must be a number' }] } : {};
    expectResponse(service, operationId, status, problemBody(status, slug, extra));
  });
});
