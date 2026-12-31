/** Historial e incidencias dentro de la app de verdad: rutas, peticiones firmadas, idempotencia y salida a mitad. */
import { afterEach, describe, expect, it } from 'vitest';
import type { DeviceLocator } from '../../src/application/ports/devicePorts';
import { activityFeature } from '../../src/composition/activityFeature';
import { startApp } from '../../src/composition/app';
import { createCore } from '../../src/composition/core';
import type { Location } from '../../src/domain/fleet';
import { h } from '../../src/interfaces/ui/dom';
import { links, PATHS } from '../../src/interfaces/ui/routes';
import { FakeAddressBar, hangingReply, headersOf, json, ManualTime, problem, sequence, settle, type Call } from '../doubles';
import { activeRide, activityEvent, finishedRide, incidents, jwt, page, zone } from '../fixtures';

type Backend = (call: Call) => Response | Promise<Response> | undefined;

afterEach(() => document.body.replaceChildren());

/** Respuestas por defecto; `backend` puede dar otra para lo que le interese a cada test. */
function usual({ url }: Call): Response {
  const { pathname } = new URL(url, 'http://app.invalid');
  const answers: Record<string, unknown> = {
    '/api/zones/zones': { items: [zone(), zone({ zoneId: 'mesa-y-lopez', name: 'Mesa y López' })] },
    '/api/rides/rides': page([finishedRide()]),
    '/api/rides/rides/ride-0456': finishedRide(),
    '/api/history/history/users/usr-0007': page([activityEvent()]),
    '/api/incidents/incidents': page([incidents.open()]),
    '/api/incidents/incidents/inc-0089': incidents.open(),
  };
  return pathname in answers ? json(200, answers[pathname]) : json(200, page([]));
}

async function start(at: string, backend: Backend = () => undefined, locate: DeviceLocator['locate'] = async () => null) {
  const time = new ManualTime();
  const address = new FakeAddressBar(at);
  const calls: Call[] = [];
  let located = 0;
  let token: string | null = jwt();
  const core = createCore({
    fetchFn: async (url, init) => {
      const call = { url, init };
      calls.push(call);
      return (await backend(call)) ?? usual(call);
    },
    localTime: () => time.now().getTime(),
    random: () => 0,
    newId: sequence('id'),
    scheduler: time,
    tokens: { load: () => token, save: (saved) => void (token = saved), clear: () => void (token = null) },
    pendingTrip: { load: () => null, save: () => undefined, clear: () => undefined },
    closureMarks: { mark: () => undefined, isMarked: () => false, clear: () => undefined },
    locator: { locate: (options) => (located++, locate(options)) },
    navigation: address,
  });
  const root = h('div', {});
  document.body.replaceChildren(root);
  startApp({ root, core, address, features: [activityFeature] });
  await settle();
  /** Lo que queda vivo además del aviso de caducidad de la sesión. */
  const idleTasks = 1;
  return {
    time,
    address,
    root,
    core,
    located: () => located,
    leftRunning: () => time.pendingTasks() - idleTasks,
    to: (part: string, method = 'GET') => calls.filter(({ url, init }) => url.startsWith(part) && init.method === method),
  };
}

const INCIDENTS = '/api/incidents/incidents';

function fillIncident(root: HTMLElement): HTMLButtonElement {
  root.querySelector<HTMLSelectElement>('#incident-type')!.value = 'BREAKDOWN';
  root.querySelector<HTMLTextAreaElement>('#incident-description')!.value = 'No frena.';
  return root.querySelector<HTMLButtonElement>('main button[type="submit"]')!;
}

describe('activity feature', () => {
  it.each([
    [links.history(), 'Historial'],
    [links.rideDetail('ride-0456'), 'Detalle del viaje'],
    [links.incidents(), 'Incidencias'],
    [links.newIncident('veh-0042'), 'Nueva incidencia'],
    [links.incidentDetail('inc-0089'), 'Detalle de la incidencia'],
  ])('%s opens «%s»', async (link, title) => {
    const { root } = await start(link);

    expect([...root.querySelectorAll('h1')].map((heading) => heading.textContent)).toEqual([title]);
    expect(root.textContent).not.toContain('Código para soporte');
  });

  it('registers only its own screens, all of them with a session', () => {
    const core = createCore({} as Parameters<typeof createCore>[0]);
    const { routes } = activityFeature(core);

    expect(routes.map(({ path }) => path).sort()).toEqual(
      [PATHS.history, PATHS.rideDetail, PATHS.incidents, PATHS.newIncident, PATHS.incidentDetail].sort(),
    );
    expect(new Set(routes.map(({ access }) => access))).toEqual(new Set(['signed-in']));
  });

  it('the history of somebody who has done nothing is empty, not a failure', async () => {
    const { root, to } = await start(links.history(), ({ url }) =>
      url.startsWith('/api/history') ? problem(404, 'not-found') : undefined,
    );

    expect(root.querySelector('main')?.textContent).toContain('Todavía no hay actividad.');
    expect(root.querySelector('main')?.textContent).not.toContain('Código para soporte');
    expect(headersOf(to('/api/history')[0]).Authorization).toBe(`Bearer ${jwt()}`);
  });

  it('a ride that has just finished is read by its id, although the list is late', async () => {
    const { root } = await start(links.rideDetail('ride-0456'), ({ url }) =>
      url.startsWith('/api/rides/rides?') ? json(200, page([activeRide()])) : undefined,
    );

    expect(root.querySelector('main .badge')?.textContent).toBe('Terminado');
  });

  it('an address with something that is not an id asks for nothing', async () => {
    const { root, to } = await start('#/incidencias/inc-1%2F..%2F..%2Fadmin');

    expect(to(INCIDENTS)).toEqual([]);
    expect(root.querySelector('main a')?.getAttribute('href')).toBe('#/incidencias');
  });

  it('leaving the history cancels its requests and leaves nothing running', async () => {
    const { address, to, leftRunning } = await start(links.history(), (call) =>
      /history|rides\?userId=usr-0007&limit/.test(call.url) ? hangingReply(call) : undefined,
    );
    const [activity] = to('/api/history');
    const [rides] = to('/api/rides/rides?userId=usr-0007&limit');

    address.goTo(links.newIncident());
    await settle();

    expect([activity.init.signal?.aborted, rides.init.signal?.aborted]).toEqual([true, true]);
    expect(leftRunning()).toBe(0);
  });
});

describe('reporting an incident', () => {
  it('sends it once, even with a double click, and opens it by its id', async () => {
    const { root, address, to, located } = await start(links.newIncident('veh-0042'), ({ init }) =>
      init.method === 'POST' ? json(201, incidents.open()) : undefined,
    );
    const button = fillIncident(root);

    button.click();
    button.click();
    await settle();

    expect(to(INCIDENTS, 'POST')).toHaveLength(1);
    expect(JSON.parse(String(to(INCIDENTS, 'POST')[0].init.body))).toEqual({
      vehicleId: 'veh-0042',
      type: 'BREAKDOWN',
      description: 'No frena.',
    });
    expect(address.history).toEqual(['#/incidencias/inc-0089']);
    expect(to(`${INCIDENTS}/inc-0089`)).toHaveLength(1);
    expect(root.querySelector('main .badge')?.textContent).toBe('Abierta');
    expect(root.querySelector('.notices')?.textContent).toContain('Incidencia enviada');
    expect(located()).toBe(0);
  });

  it('while the service is down keeps the same key, in the automatic retries and in those of the user', async () => {
    let isDown = true;
    const { root, time, to } = await start(links.newIncident('veh-0042'), ({ init }) => {
      if (init.method !== 'POST') {
        return undefined;
      }
      return isDown ? problem(503, 'dependency-unavailable') : json(200, incidents.open());
    });
    const button = fillIncident(root);
    button.click();
    await time.advance(5000);
    expect(root.querySelector('.notice-error')?.textContent).toContain('Código para soporte');

    isDown = false;
    button.click();
    await settle();

    const keys = to(INCIDENTS, 'POST').map((call) => headersOf(call)['Idempotency-Key']);
    expect(keys).toHaveLength(4);
    expect(new Set(keys).size).toBe(1);
    expect(root.querySelector('h1')?.textContent).toBe('Detalle de la incidencia');
  });

  it('leaving while it is sent and the location is searched leaves nothing running', async () => {
    let search: AbortSignal | undefined;
    const never = ({ signal }: { signal?: AbortSignal } = {}) => ((search = signal), new Promise<Location | null>(() => undefined));
    const { root, address, to, leftRunning, located } = await start(
      links.newIncident('veh-0042'),
      (call) => (call.init.method === 'POST' ? hangingReply(call) : undefined),
      never,
    );
    const button = fillIncident(root);
    button.click();
    await settle();
    address.goTo(links.incidents());
    await settle();
    expect(to(INCIDENTS, 'POST')[0].init.signal?.aborted).toBe(true);

    address.goTo(links.newIncident());
    await settle();
    root.querySelector<HTMLInputElement>('#incident-location')?.click();
    expect(located()).toBe(1);
    address.goTo(links.incidents());
    await settle();

    expect(search?.aborted).toBe(true);
    expect(address.read()).toBe('#/incidencias');
    expect(leftRunning()).toBe(0);
  });
});
