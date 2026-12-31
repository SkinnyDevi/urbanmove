/** Las pantallas de la cuenta con todo de verdad menos el navegador y la red: qué responde cada servicio y qué se ve. */
import { startApp } from '../../../src/composition/app';
import { accountFeature } from '../../../src/composition/accountFeature';
import { createCore, type FeatureFactory } from '../../../src/composition/core';
import { h } from '../../../src/interfaces/ui/dom';
import { PATHS } from '../../../src/interfaces/ui/routes';
import { StoredClosureMarks, StoredPendingTrip, StoredToken, TolerantStorage } from '../../../src/infrastructure/browserStorage';
import { FakeAddressBar, json, ManualTime, noContent, settle, type Call, type Reply } from '../../doubles';
import { CORRELATION_ID, page, profile, USER_ID, zone } from '../../fixtures';

/** Respuestas por operación, p. ej. `GET /profiles/me`; se usan por orden y, al acabarse, vale la respuesta normal. */
export type Backend = Partial<Record<string, Reply[]>>;

/** Lo que responde un sistema sano a una persona con perfil y sin nada en marcha. */
const HEALTHY: Record<string, () => Response> = {
  'GET /profiles/me': () => json(200, profile()),
  'DELETE /profiles/me': noContent,
  'DELETE /auth/me': noContent,
  'GET /zones': () => json(200, { items: [zone(), zone({ zoneId: 'vegueta', name: 'Vegueta' })] }),
  'GET /rides': () => json(200, page([])),
  'GET /reservations': () => json(200, page([])),
};

export function operationOf({ url, init }: Call): string {
  return `${init.method} ${url.replace(/^\/api\/[^/]+/, '').replace(/\?.*$/, '')}`;
}

/** Con sesión siempre hay una tarea programada: la que vigila que no caduque. */
export const SESSION_WATCH = 1;

/** Las pantallas de las demás features, para ver que se llega a ellas. */
const otherScreens: FeatureFactory = () => ({
  routes: [PATHS.home, PATHS.vehicles, PATHS.ride, PATHS.history, PATHS.rideDetail, PATHS.incidents].map((path) => ({
    path,
    title: `Pantalla ${path}`,
    access: 'signed-in',
    render: () => h('p', {}, path),
  })),
});

export interface Start {
  at: string;
  backend?: Backend;
  /** Token guardado en la pestaña. */
  saved?: string;
  marked?: boolean;
  /** Almacenamiento de otra `start`, como al recargar la página. */
  storage?: Storages;
}

interface Storages {
  tab: TolerantStorage;
  device: TolerantStorage;
}

function emptyStorage(): TolerantStorage {
  // Sin almacenamiento en el navegador guarda en memoria, que aquí es justo lo que hace falta.
  return new TolerantStorage(() => {
    throw new Error('no storage');
  });
}

export async function start({ at, backend = {}, saved, marked, storage }: Start) {
  const time = new ManualTime();
  const address = new FakeAddressBar(at);
  const calls: Call[] = [];
  const kept = storage ?? { tab: emptyStorage(), device: emptyStorage() };
  const tokens = new StoredToken(kept.tab);
  const closureMarks = new StoredClosureMarks(kept.device);
  if (saved) {
    tokens.save(saved);
  }
  if (marked) {
    closureMarks.mark(USER_ID);
  }
  const core = createCore({
    fetchFn: async (url, init) => {
      const call = { url, init };
      calls.push(call);
      const reply = backend[operationOf(call)]?.shift() ?? HEALTHY[operationOf(call)];
      if (reply === undefined) {
        throw new Error(`Unexpected request: ${operationOf(call)}`);
      }
      if (reply instanceof Error) {
        throw reply;
      }
      return typeof reply === 'function' ? reply(call) : reply;
    },
    localTime: () => time.now().getTime(),
    random: () => 0,
    newId: () => CORRELATION_ID,
    scheduler: time,
    tokens,
    pendingTrip: new StoredPendingTrip(kept.tab),
    closureMarks,
    locator: { locate: async () => null },
    navigation: address,
  });
  /** Lo que se ha traído a la vista, con el texto que tenía. jsdom no desplaza nada ni tiene esta función. */
  const broughtIntoView: Array<[text: string | null, how: unknown]> = [];
  Element.prototype.scrollIntoView = function (how) {
    broughtIntoView.push([this.textContent, how]);
  };
  const root = h('div', {});
  document.body.replaceChildren(root);
  startApp({ root, core, address, features: [accountFeature, otherScreens] });
  await settle();
  const operations = () => calls.map(operationOf);
  return { ...screenOf(root), root, core, time, address, calls, operations, broughtIntoView, storage: kept, isMarked: () => closureMarks.isMarked(USER_ID) };
}

/** Lo que se ve y se puede hacer en la página, buscado como lo buscaría la persona: por su etiqueta o su texto. */
function screenOf(root: HTMLElement) {
  const main = () => root.querySelector<HTMLElement>('main')!;
  const visible = (element: HTMLElement) => element.closest('[hidden]') === null;
  const control = <T extends HTMLInputElement | HTMLSelectElement = HTMLInputElement>(label: string): T => {
    const found = [...main().querySelectorAll('label')].find(({ textContent }) => textContent === label)?.control;
    if (!found) {
      throw new Error(`No field labelled ${label}`);
    }
    return found as HTMLElement as T;
  };
  const button = (text: string): HTMLButtonElement => {
    const found = [...root.querySelectorAll('button')].find((item) => item.textContent === text && visible(item));
    if (!found) {
      throw new Error(`No button ${text}`);
    }
    return found;
  };
  return {
    main,
    control,
    button,
    buttons: () => [...main().querySelectorAll('button')].filter(visible).map(({ textContent }) => textContent),
    fill: (values: Record<string, string>) => Object.entries(values).forEach(([label, value]) => (control(label).value = value)),
    /** Pulsa como con el teclado: con el foco en el botón. */
    press: async (text: string) => {
      const target = button(text);
      target.focus();
      target.click();
      await settle();
    },
    title: () => main().querySelector('h1')?.textContent,
    /** El formulario del perfil y la baja tienen cada uno el suyo. */
    alert: () => [...main().querySelectorAll('[role="alert"]')].map(({ textContent }) => textContent).join(''),
    notices: () => [...root.querySelectorAll('.notice')].map(({ textContent }) => textContent),
    errorOf: (label: string) => {
      const described = control(label).getAttribute('aria-describedby')?.split(' ') ?? [];
      const error = described.map((id) => document.getElementById(id)).find((element) => element?.classList.contains('field-error'));
      return control(label).getAttribute('aria-invalid') === 'true' ? error?.textContent : undefined;
    },
  };
}
