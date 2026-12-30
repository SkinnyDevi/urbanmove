/** Listado de incidencias y sus filtros. */
import { afterEach, describe, expect, it } from 'vitest';
import type { IncidentQuery } from '../../../src/application/ports/activityPorts';
import { ApiError } from '../../../src/application/apiError';
import type { RequestOptions } from '../../../src/application/ports/devicePorts';
import type { Page } from '../../../src/domain/fleet';
import type { Incident } from '../../../src/domain/incident';
import { incidentListView } from '../../../src/interfaces/ui/activity/incidentListView';
import { when } from '../../../src/interfaces/ui/labels';
import { settle } from '../../doubles';
import { CORRELATION_ID, incidents, page, USER_ID } from '../../fixtures';
import { buttonNamed, deferred, factsOf, headingsOf, labelsOf, openScreen, press, zones } from './support';

afterEach(() => document.body.replaceChildren());

async function open() {
  const { requests, request } = deferred<Page<Incident>>();
  const queries: IncidentQuery[] = [];
  const list = (query: IncidentQuery, options?: RequestOptions) => (queries.push(query), request(options?.signal));
  const screen = await openScreen((context) => incidentListView({ incidents: { list }, zones }, context));
  const choose = async (label: string, value: string) => {
    const control = [...screen.element.querySelectorAll('select')].find((select) => select.labels[0].textContent === label)!;
    control.focus();
    control.value = value;
    control.dispatchEvent(new Event('change'));
    await settle();
    return control;
  };
  const answer = async (value: Page<Incident>) => {
    requests.at(-1)?.answer(value);
    await settle();
  };
  return { ...screen, requests, queries, choose, answer };
}

describe('incidents', () => {
  it('lists those of the user, each with a link to its detail, and another to report one', async () => {
    const { element, queries, answer } = await open();

    await answer(page([incidents.open()]));

    expect(queries).toEqual([{ userId: USER_ID, statuses: [] }]);
    const link = element.querySelector('li a');
    expect(link?.textContent).toBe(`Avería · ${when(incidents.open().reportedAt)}`);
    expect(link?.getAttribute('href')).toBe('#/incidencias/inc-0089');
    expect(element.querySelector('.badge')?.textContent).toBe('Abierta');
    expect(factsOf(element)).toEqual({ Vehículo: 'veh-0042', Zona: 'Campus de Tafira (ULPGC)' });
    expect(element.querySelector('a[href="#/incidencias/nueva"]')).not.toBeNull();
  });

  it('each incident is a heading right below the one of the screen', async () => {
    const { element, answer } = await open();

    await answer(page([incidents.open()]));

    expect(headingsOf(element)).toEqual([`H2 Avería · ${when(incidents.open().reportedAt)}`]);
  });

  it('the filters have a label and offer every value', async () => {
    const { element } = await open();
    const optionsOf = (select: HTMLSelectElement) => [...select.options].map((option) => option.textContent);

    expect(labelsOf(element)).toEqual(['Estado', 'Tipo']);
    expect([...element.querySelectorAll('select')].map(optionsOf)).toEqual([
      ['Cualquiera', 'Abierta', 'En curso', 'Resuelta', 'Rechazada'],
      ['Cualquiera', 'Avería', 'Vandalismo', 'Problema de bloqueo', 'Vehículo desaparecido'],
    ]);
  });

  it('filters by status and type, keeping the focus in the filter', async () => {
    const { element, queries, choose, answer } = await open();
    await answer(page([incidents.open()]));

    await choose('Estado', 'RESOLVED');
    const type = await choose('Tipo', 'VANDALISM');
    await answer(page([incidents.resolved()]));

    expect(queries.slice(1)).toEqual([
      { userId: USER_ID, statuses: ['RESOLVED'] },
      { userId: USER_ID, statuses: ['RESOLVED'], type: 'VANDALISM' },
    ]);
    expect([...element.querySelectorAll('.badge')].map((badge) => badge.textContent)).toEqual(['Resuelta']);
    expect(document.activeElement).toBe(type);
  });

  it.each([
    ['Estado', 'OPEN'],
    ['Tipo', 'BREAKDOWN'],
  ])('announces how many there are after changing «%s», but not when the screen opens', async (label, value) => {
    const { element, choose, answer } = await open();
    const announced = () => element.querySelector('[role="status"]')?.textContent;
    await answer(page([incidents.open()]));
    expect(announced()).toBe('');

    await choose(label, value);
    await answer(page([incidents.open(), incidents.open()]));

    expect(announced()).toBe('2 resultados.');
  });

  it('changing the filter cancels the previous list, which can no longer paint anything', async () => {
    const { element, requests, choose, answer } = await open();

    await choose('Estado', 'REJECTED');
    expect([requests[0].signal?.aborted, requests[1].signal?.aborted]).toEqual([true, false]);
    await answer(page([incidents.rejected()]));
    requests[0].answer(page([incidents.open()]));
    await settle();

    expect([...element.querySelectorAll('.badge')].map((badge) => badge.textContent)).toEqual(['Rechazada']);
  });

  it('loads more with the same filter', async () => {
    const { element, queries, choose, answer } = await open();
    await choose('Estado', 'OPEN');
    await answer(page([incidents.open()], 'c1'));

    await press(buttonNamed(element, 'Cargar más incidencias'));
    await answer(page([incidents.open()]));

    expect(queries.at(-1)).toEqual({ userId: USER_ID, statuses: ['OPEN'], cursor: 'c1' });
    expect(element.querySelectorAll('li')).toHaveLength(2);
  });

  it('tells an empty list from an empty search', async () => {
    const { element, choose, answer } = await open();
    await answer(page<Incident>([]));
    expect(element.textContent).toContain('No has informado de ninguna incidencia.');

    await choose('Tipo', 'BREAKDOWN');
    await answer(page<Incident>([]));

    expect(element.textContent).toContain('No tienes incidencias con ese filtro.');
  });

  it('a failure shows its code and can be retried', async () => {
    const { element, requests, answer } = await open();
    requests[0].fail(ApiError.network(CORRELATION_ID, 'timeout'));
    await settle();
    expect(element.textContent).toContain(CORRELATION_ID);

    await press(buttonNamed(element, 'Reintentar'));
    await answer(page([incidents.open()]));

    expect(element.querySelectorAll('li')).toHaveLength(1);
  });

  it('leaving cancels the list, also after filtering', async () => {
    const { requests, choose, leaving } = await open();
    await choose('Estado', 'OPEN');

    leaving.abort();

    expect(requests[1].signal?.aborted).toBe(true);
  });
});
