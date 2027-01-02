/** La app de verdad con la feature del trayecto y servicios falsos que responden por operación del contrato. */
import { startApp } from '../../../src/composition/app';
import { createCore, type FeatureFactory } from '../../../src/composition/core';
import { tripFeature } from '../../../src/composition/tripFeature';
import { StoredClosureMarks, StoredPendingTrip, StoredToken, TolerantStorage } from '../../../src/infrastructure/browserStorage';
import { h } from '../../../src/interfaces/ui/dom';
import { PATHS, type Route } from '../../../src/interfaces/ui/routes';
import { FakeAddressBar, json, ManualTime, sequence, settle, type Call } from '../../doubles';
import { jwt, page, vehicle, zone } from '../../fixtures';

export type Operation =
  | 'listZones'
  | 'listVehicleAvailability'
  | 'createReservation'
  | 'listReservations'
  | 'getReservation'
  | 'cancelReservation'
  | 'startRide'
  | 'listRides'
  | 'getRide'
  | 'finishRide';

export type Services = Record<Operation, (call: Call) => Response | Promise<Response>>;

export const ZONES = [zone(), zone({ zoneId: 'mesa-y-lopez', name: 'Mesa y López' })];

const idle = (): Services => ({
  listZones: () => json(200, { items: ZONES }),
  listVehicleAvailability: () => json(200, page([vehicle(), vehicle({ vehicleId: 'veh-0050', vehicleType: 'BIKE' })])),
  createReservation: unexpected,
  listReservations: () => json(200, page([])),
  getReservation: unexpected,
  cancelReservation: unexpected,
  startRide: unexpected,
  listRides: () => json(200, page([])),
  getRide: unexpected,
  finishRide: unexpected,
});

function unexpected({ url, init }: Call): never {
  throw new Error(`Unexpected request: ${init.method} ${url}`);
}

export function operationOf({ url, init }: Call): Operation {
  const path = url.split('?')[0];
  const [, service, , ...rest] = path.split('/').filter(Boolean);
  const isPost = init.method === 'POST';
  switch (service) {
    case 'zones':
      return 'listZones';
    case 'availability':
      if (path !== '/api/availability/availability/vehicles') {
        throw new Error(`Forbidden request: ${url}`);
      }
      return 'listVehicleAvailability';
    case 'reservations':
      return rest.length === 0 ? (isPost ? 'createReservation' : 'listReservations') : isPost ? 'cancelReservation' : 'getReservation';
    default:
      return rest.length === 0 ? (isPost ? 'startRide' : 'listRides') : isPost ? 'finishRide' : 'getRide';
  }
}

/** Pantallas de las demás features a las que se llega desde estas. */
const neighbours: FeatureFactory = () => ({
  routes: [
    { path: PATHS.login, title: 'Entrar', access: 'public', render: () => h('p', {}) },
    ...[PATHS.history, PATHS.rideDetail, PATHS.incidents, PATHS.newIncident, PATHS.incidentDetail, PATHS.profile].map(
      (path): Route => ({ path, title: path, access: 'signed-in', render: () => h('p', {}) }),
    ),
  ],
});

export interface AppOptions {
  at?: string;
  services?: Partial<Services>;
  /** Como si se recargara la página a esta hora: conserva lo que la app anterior dejó en la pestaña. */
  reloadedAt?: Date;
  /** Lo que se adelanta el reloj del dispositivo. */
  deviceAheadMs?: number;
}

export async function openApp({ at = '#/vehiculos', services: given = {}, reloadedAt, deviceAheadMs = 0 }: AppOptions = {}) {
  if (!reloadedAt) {
    sessionStorage.clear();
  }
  const time = new ManualTime(reloadedAt);
  /** Se puede cambiar a mitad de la prueba. */
  const device = { aheadMs: deviceAheadMs };
  const address = new FakeAddressBar(at);
  const calls: Call[] = [];
  /** Se pueden cambiar a mitad de la prueba. */
  const services = { ...idle(), ...given };
  const tokens = new StoredToken(new TolerantStorage(() => sessionStorage));
  tokens.save(jwt());
  const core = createCore({
    fetchFn: async (url, init) => {
      const call = { url, init };
      calls.push(call);
      const response = await services[operationOf(call)](call);
      response.headers.set('Date', time.now().toUTCString());
      return response;
    },
    localTime: () => time.now().getTime() + device.aheadMs,
    random: () => 0,
    newId: sequence('id'),
    scheduler: time,
    tokens,
    pendingTrip: new StoredPendingTrip(new TolerantStorage(() => sessionStorage)),
    closureMarks: new StoredClosureMarks(new TolerantStorage(() => sessionStorage)),
    locator: { locate: async () => null },
    navigation: address,
  });
  const root = h('div', {});
  document.body.replaceChildren(root);
  startApp({ root, core, address, features: [tripFeature, neighbours] });
  await settle();
  const main = () => root.querySelector('main')!;
  return {
    time,
    device,
    address,
    calls,
    core,
    root,
    main,
    services,
    sent: (operation: Operation) => calls.filter((call) => operationOf(call) === operation),
    notices: () => [...root.querySelectorAll('.notice')].map((notice) => notice.textContent),
    /** Botón o enlace por su nombre accesible. */
    named: (name: string) =>
      [...main().querySelectorAll<HTMLElement>('button, a')].find(
        (element) => (element.getAttribute('aria-label') ?? element.textContent) === name && !element.hidden,
      )!,
    /** Campo por el texto de su etiqueta. */
    labelled: (label: string) => {
      const found = [...main().querySelectorAll('label')].find((element) => element.textContent === label);
      return main().querySelector<HTMLInputElement | HTMLSelectElement>(`#${found?.htmlFor}`)!;
    },
    /** Encabezados en orden, con su nivel. */
    headings: () => [...main().querySelectorAll('h1, h2, h3, h4')].map(({ tagName, textContent }) => `${tagName} ${textContent}`),
    /** Datos de la tarjeta, por su nombre. */
    facts: () =>
      Object.fromEntries([...main().querySelectorAll('dt')].map((name) => [name.textContent, name.nextElementSibling?.textContent])),
    status: () => main().querySelector('.trip-status')?.textContent,
    clock: () => main().querySelector('[role="timer"]')?.textContent,
    /** Esperas de la pantalla: la sesión tiene siempre la suya, que vigila la caducidad. */
    screenTasks: () => time.pendingTasks() - 1,
  };
}

export type App = Awaited<ReturnType<typeof openApp>>;

export async function press(element: HTMLElement): Promise<void> {
  element.click();
  await settle();
}

export function choose(control: HTMLInputElement | HTMLSelectElement, value: string): void {
  control.value = value;
  control.dispatchEvent(new Event('change', { bubbles: true }));
}

/** Como en un navegador, que quita el foco al botón pulsado cuando se deshabilita: jsdom no lo hace. */
export async function pressLosingFocus(button: HTMLElement): Promise<void> {
  button.focus();
  button.click();
  button.blur();
  await settle();
}
