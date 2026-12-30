/** Detalle de una incidencia: lo que se enseña, lo que es interno y qué pasa si no se puede ver. */
import { afterEach, describe, expect, it } from 'vitest';
import type { Incident } from '../../../src/domain/incident';
import { incidentDetailView } from '../../../src/interfaces/ui/activity/incidentDetailView';
import { when } from '../../../src/interfaces/ui/labels';
import { settle } from '../../doubles';
import { CORRELATION_ID, incidents } from '../../fixtures';
import { factsOf, failure, linksOf, openScreen, reader, zones } from './support';

afterEach(() => document.body.replaceChildren());

async function openIncident(id = 'inc-0089') {
  const found = reader<Incident>();
  const screen = await openScreen((context) => incidentDetailView({ incidents: found, zones }, context), { params: { id } });
  return { ...screen, ...found };
}

describe('detail of an incident', () => {
  async function shown(incident: Incident) {
    const { element, requests } = await openIncident();
    requests[0].answer(incident);
    await settle();
    return { element, status: element.querySelector('.badge')?.textContent, facts: factsOf(element) };
  }

  it('an open one shows what was sent', async () => {
    const { element, status, facts } = await shown(incidents.open());

    expect([element.querySelector('h2')?.textContent, status]).toEqual(['Avería', 'Abierta']);
    expect(facts).toEqual({
      Vehículo: 'Patinete veh-0042',
      Zona: 'Campus de Tafira (ULPGC)',
      Ubicación: '28.0725, -15.4514',
      Enviada: when('2026-12-01T08:30:00.000Z'),
      Descripción: 'El cable del freno trasero está suelto.',
    });
  });

  it('one without a location does not mention it', async () => {
    expect((await shown({ ...incidents.open(), location: undefined })).facts).not.toHaveProperty('Ubicación');
  });

  it('one in progress tells since when', async () => {
    const { status, facts } = await shown(incidents.inProgress());

    expect([status, facts['En curso desde']]).toEqual(['En curso', when('2026-12-01T08:45:00.000Z')]);
  });

  it('a resolved one tells how and when', async () => {
    const { status, facts } = await shown(incidents.resolved());

    expect([status, facts['Resolución'], facts['Cerrada']]).toEqual([
      'Resuelta',
      'Cable del freno sustituido.',
      when('2026-12-01T08:58:00.000Z'),
    ]);
  });

  it('a rejected one tells why', async () => {
    const { status, facts } = await shown(incidents.rejected());

    expect([status, facts['Motivo del rechazo']]).toEqual(['Rechazada', 'Aviso duplicado.']);
  });

  it('the internal data are not shown', async () => {
    const { element } = await shown({
      ...incidents.resolved(),
      maintenanceOrderId: 'mnt-0012',
      maintenanceRelayStatus: 'FAILED',
      maintenanceRelayAttempts: 5,
      maintenanceRelayLastError: 'HTTP 422 from maintenance',
    });

    expect(element.textContent).not.toMatch(/mnt-0012|FAILED|422|usr-0102/);
  });

  it.each(['inc-', 'INC-1', 'nueva', 'inc-1/start'])('does not ask for %j', async (id) => {
    const { element, ids } = await openIncident(id);

    expect(ids).toEqual([]);
    expect(element.textContent).toContain('No existe ninguna incidencia en esta dirección.');
    expect(linksOf(element)).toEqual(['#/incidencias']);
  });

  it('one that belongs to somebody else is explained', async () => {
    const { element, requests } = await openIncident();

    requests[0].fail(failure(403, 'forbidden'));
    await settle();

    expect(element.textContent).toContain('Esta incidencia no es tuya, así que no puedes verla.');
    expect(element.textContent).toContain(CORRELATION_ID);
  });
});
