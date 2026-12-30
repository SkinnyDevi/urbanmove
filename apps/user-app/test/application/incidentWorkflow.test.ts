/** Informar de una incidencia: qué datos valen y qué Idempotency-Key lleva cada intento. */
import { describe, expect, it } from 'vitest';
import { ApiError, CancelledError } from '../../src/application/apiError';
import { IdempotentActions } from '../../src/application/idempotentActions';
import { checkDraft, IncidentWorkflow, vehicleIdFrom, type IncidentDraft } from '../../src/application/incidentWorkflow';
import type { Incident, IncidentReport } from '../../src/domain/incident';
import { sequence } from '../doubles';
import { CORRELATION_ID, incidents } from '../fixtures';

const DRAFT: IncidentDraft = { vehicleId: 'veh-0042', type: 'BREAKDOWN', description: 'No frena.' };
const REPORT: IncidentReport = { vehicleId: 'veh-0042', type: 'BREAKDOWN', description: 'No frena.' };

describe('vehicle identifier', () => {
  it.each(['veh-0042', 'veh-a', 'veh-1-b'])('accepts %s', (id) => {
    expect(vehicleIdFrom(id)).toBe(id);
  });

  it.each([null, '', 'veh-', '0042', 'VEH-0042', ' veh-0042', 'veh-0042\n', 'veh-0042/../..', 'veh-<b>', 'xveh-1'])('refuses %j', (text) => {
    expect(vehicleIdFrom(text)).toBeNull();
  });
});

describe('incident draft', () => {
  it('becomes a report when everything is right', () => {
    expect(checkDraft(DRAFT)).toEqual({ kind: 'valid', report: REPORT });
  });

  it('forgives the capital letter and the spaces that phones add to the vehicle', () => {
    expect(checkDraft({ ...DRAFT, vehicleId: ' Veh-0042 ' })).toEqual({ kind: 'valid', report: REPORT });
  });

  it('tells all the problems at once', () => {
    const check = checkDraft({ vehicleId: '42', type: '', description: '  ' });

    expect(check).toEqual({
      kind: 'invalid',
      problems: {
        vehicleId: 'Escribe el identificador del vehículo, por ejemplo veh-0042',
        type: 'Elige qué ha pasado',
        description: 'Este dato es obligatorio',
      },
    });
  });

  it.each<[keyof IncidentDraft, string]>([
    ['vehicleId', 'bike-1'],
    ['type', 'FLAT_TYRE'],
    ['description', 'x'.repeat(1001)],
  ])('a wrong %s is the only problem', (name, value) => {
    const check = checkDraft({ ...DRAFT, [name]: value });

    expect(check.kind === 'invalid' && Object.entries(check.problems).filter(([, problem]) => problem !== null)).toEqual([
      [name, expect.any(String)],
    ]);
  });
});

describe('sending a report', () => {
  /** Servicio que da cada respuesta en orden y apunta la clave de cada petición. */
  function open(...answers: Array<Error | Incident>) {
    const keys: string[] = [];
    const reporter = {
      report: async (_report: IncidentReport, key: string) => {
        keys.push(key);
        const answer = answers.shift() ?? incidents.open();
        if (answer instanceof Error) {
          throw answer;
        }
        return answer;
      },
    };
    const workflow = new IncidentWorkflow(reporter, new IdempotentActions(sequence()));
    return { keys, send: (changes: Partial<IncidentReport> = {}) => workflow.report({ ...REPORT, ...changes }, {}) };
  }

  it.each([
    ['there is no answer', ApiError.network(CORRELATION_ID, 'timeout')],
    ['the user leaves', new CancelledError()],
  ])('repeats the key when %s, because it may have arrived', async (_name, failure) => {
    const { keys, send } = open(failure);

    await expect(send()).rejects.toBe(failure);
    await expect(send()).resolves.toEqual(incidents.open());

    expect(keys).toEqual(['key-1', 'key-1']);
  });

  it.each<[string, Partial<IncidentReport>]>([
    ['the vehicle', { vehicleId: 'veh-0001' }],
    ['the type', { type: 'VANDALISM' }],
    ['the description', { description: 'No frena nada.' }],
    ['the location', { location: { lat: 28.1, lon: -15.4 } }],
  ])('uses another key if %s changes', async (_name, changes) => {
    const { keys, send } = open(ApiError.network(CORRELATION_ID, 'timeout'));

    await expect(send()).rejects.toThrow(ApiError);
    await send(changes);

    expect(keys).toEqual(['key-1', 'key-2']);
  });

  it.each([
    ['resolved', incidents.resolved()],
    ['rejected', incidents.rejected()],
  ])('if the one that got lost is already %s, reports a new one with another key', async (_status, old) => {
    const fresh: Incident = { ...incidents.open(), incidentId: 'inc-0090' };
    const { keys, send } = open(ApiError.network(CORRELATION_ID, 'timeout'), old, fresh);
    await expect(send()).rejects.toThrow(ApiError);

    await expect(send()).resolves.toEqual(fresh);

    expect(keys).toEqual(['key-1', 'key-1', 'key-2']);
  });

  it.each([
    ['open', incidents.open()],
    ['in progress', incidents.inProgress()],
  ])('if the one that got lost is still %s, returns it without reporting another', async (_status, old) => {
    const { keys, send } = open(ApiError.network(CORRELATION_ID, 'timeout'), old);
    await expect(send()).rejects.toThrow(ApiError);

    await expect(send()).resolves.toEqual(old);

    expect(keys).toEqual(['key-1', 'key-1']);
  });

  it('two equal reports, the first one done, are two incidents', async () => {
    const { keys, send } = open();

    await send();
    await send();

    expect(keys).toEqual(['key-1', 'key-2']);
  });

  it('two calls at once send only one', async () => {
    const { keys, send } = open();

    await Promise.all([send(), send()]);

    expect(keys).toHaveLength(1);
  });
});
