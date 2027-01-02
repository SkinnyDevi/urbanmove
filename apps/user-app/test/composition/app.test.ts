/** La app entera con un navegador falso: sesión, navegación y cómo aporta una feature sus pantallas. */
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError, UserFacingError } from '../../src/application/apiError';
import { startApp } from '../../src/composition/app';
import { browserPlatform, createCore, type AppCore, type Feature, type Platform } from '../../src/composition/core';
import { TolerantStorage, StoredClosureMarks, StoredPendingTrip, StoredToken } from '../../src/infrastructure/browserStorage';
import { h } from '../../src/interfaces/ui/dom';
import { links, PATHS, type Route } from '../../src/interfaces/ui/routes';
import { FakeAddressBar, headersOf, json, ManualTime, problem, sequence, settle, type Call } from '../doubles';
import { activeReservation, activeRide, finishedRide, jwt, NOW, page, USER_ID } from '../fixtures';

type Backend = (call: Call) => Response;

const idle: Backend = () => json(200, page([]));
const riding: Backend = ({ url }) => json(200, url.includes('/rides/rides/') ? activeRide() : page(url.includes('/rides') ? [activeRide()] : []));
const reserved: Backend = ({ url }) => {
  if (url.startsWith('/api/rides')) {
    return json(200, page([]));
  }
  return json(200, url.includes('/res-') ? activeReservation() : page([activeReservation()]));
};

/** Pantallas mínimas, registradas como lo hará cada feature. */
function screens(core: AppCore): Feature {
  const screen = (path: string): Route => ({ path, title: path, access: 'signed-in', render: () => h('p', {}, path) });
  return {
    routes: [
      { path: PATHS.login, title: 'Entrar', access: 'public', render: () => h('form', {}) },
      screen(PATHS.home),
      screen(PATHS.history),
      screen(PATHS.incidentDetail),
      screen(PATHS.profile),
    ],
    guard: ({ userId }) => (core.closureMarks.isMarked(userId) ? links.profile() : null),
  };
}

function start({ backend = idle, saved, at = '#/' }: { backend?: Backend; saved?: string; at?: string } = {}) {
  const time = new ManualTime();
  const address = new FakeAddressBar(at);
  const calls: Call[] = [];
  const platform: Platform = {
    fetchFn: async (url, init) => {
      calls.push({ url, init });
      const response = backend({ url, init });
      response.headers.set('Date', time.now().toUTCString());
      return response;
    },
    localTime: () => time.now().getTime(),
    random: () => 0,
    newId: sequence('id'),
    scheduler: time,
    tokens: new StoredToken(new TolerantStorage(() => sessionStorage)),
    pendingTrip: new StoredPendingTrip(new TolerantStorage(() => sessionStorage)),
    closureMarks: new StoredClosureMarks(new TolerantStorage(() => sessionStorage)),
    locator: { locate: async () => null },
    navigation: address,
  };
  if (saved) {
    platform.tokens.save(saved);
  }
  const root = h('div', {});
  document.body.replaceChildren(root);
  const core = createCore(platform);
  const install = () => startApp({ root, core, address, features: [screens, () => ({ routes: [] })] });
  const nav = () => [...root.querySelectorAll('nav li:not([hidden]) a')].map((link) => link.textContent);
  return { time, address, calls, core, root, install, nav };
}

describe('app', () => {
  beforeEach(() => sessionStorage.clear());

  it('without a session asks to log in and shows neither the navigation nor the way out', async () => {
    const { install, address, root, calls } = start();

    install();
    await settle();

    expect(address.read()).toBe('#/entrar');
    expect(root.querySelector('nav')?.hidden).toBe(true);
    expect(root.querySelector('header button')).toMatchObject({ hidden: true });
    expect(calls).toHaveLength(0);
  });

  it('a feature opens the session with the token of the login, without touching main', async () => {
    const { install, address, core, root, nav, calls } = start();
    install();

    core.session.open(jwt());
    await settle();

    expect(address.read()).toBe('#/');
    expect(root.querySelector('nav')?.hidden).toBe(false);
    expect(root.querySelector('nav')?.getAttribute('aria-label')).toBe('Principal');
    expect(nav()).toEqual(['Vehículos', 'Historial', 'Incidencias', 'Perfil']);
    expect(headersOf(calls[0]).Authorization).toBe(`Bearer ${jwt()}`);
  });

  it.each([
    ['ride', riding, 'Mi viaje', links.ride()],
    ['reservation', reserved, 'Mi reserva', links.reservation()],
  ])('recovers the session on reload and shows in the navigation the active %s', async (_name, backend, label, link) => {
    const { install, root, nav } = start({ backend, saved: jwt(), at: links.history() });

    install();
    await settle();

    expect(nav()).toContain(label);
    expect(root.querySelector(`nav a[href="${link}"]`)?.textContent).toBe(label);
  });

  it('marks the current section, also in its detail pages', async () => {
    const { install, address, root } = start({ saved: jwt() });
    const current = () => [...root.querySelectorAll('[aria-current="page"]')].map((link) => link.textContent);
    install();
    expect(current()).toEqual([]);

    address.goTo(links.incidentDetail('inc-1'));
    await settle();
    expect(current()).toEqual(['Incidencias']);
    address.goTo(links.history());
    await settle();

    expect(current()).toEqual(['Historial']);
  });

  it('the exit button closes the session and forgets everything about it', async () => {
    const { install, address, core, root, nav, time } = start({ saved: jwt(), backend: riding });
    install();
    await settle();

    root.querySelector<HTMLButtonElement>('header button')?.click();

    expect(address.read()).toBe('#/entrar');
    expect(root.textContent).toContain('Has salido de tu cuenta.');
    expect([core.session.current(), core.activeTrip.known()]).toEqual([null, { kind: 'none' }]);
    expect(nav()).not.toContain('Mi viaje');
    await time.advance(5000);
    expect(time.pendingTasks()).toBe(0);
  });

  it('a 401 from any service closes the session with a single notice', async () => {
    const { install, address, root } = start({ saved: jwt(), backend: () => problem(401, 'unauthorized') });

    install();
    await settle();

    expect(address.read()).toBe('#/entrar');
    expect([...root.querySelectorAll('.notice span')].map((notice) => notice.textContent)).toEqual([
      'La sesión ha caducado o no es válida. Vuelve a entrar.',
    ]);
  });

  it('the session closes with a notice when the token expires', async () => {
    const { install, address, root, time } = start({ saved: jwt({ exp: NOW.getTime() / 1000 + 600 }) });
    install();

    await time.advance(602_000);

    expect(address.read()).toBe('#/entrar');
    expect(root.textContent).toContain('La sesión ha caducado. Vuelve a entrar.');
  });

  it('a half-finished account closure is resumed on reload through the guard of its feature', () => {
    const { install, address, core } = start({ saved: jwt(), at: links.history() });
    core.closureMarks.mark(USER_ID);

    install();

    expect(address.read()).toBe('#/perfil');
  });

  it('works without screens, as before the features arrive', () => {
    const { core, address, root } = start();

    startApp({ root, core, address, features: [] });

    expect(root.querySelector('h1')?.textContent).toBe('Página no encontrada');
  });

  it('a list that is behind does not leave a finished ride in the navigation', async () => {
    const { install, nav } = start({
      saved: jwt(),
      backend: ({ url }) => json(200, url.includes('/ride-') ? finishedRide() : page(url.startsWith('/api/rides') ? [activeRide()] : [])),
    });

    install();
    await settle();

    expect(nav()).not.toContain('Mi viaje');
  });
});

describe('when the session changes', () => {
  const NEXT_USER = 'usr-0008';
  const userOf = (call: Call) => JSON.parse(atob(headersOf(call).Authorization.split('.')[1])).sub as string;
  const reopen = (core: AppCore, how: 'after closing' | 'over the open one') => {
    if (how === 'after closing') {
      core.session.close('logout');
    }
    core.session.open(jwt({ sub: NEXT_USER }));
  };

  beforeEach(() => sessionStorage.clear());

  describe.each(['after closing', 'over the open one'] as const)('%s', (how) => {
    it('the trip search of the previous person is cancelled and shows nothing to the next one', async () => {
      const { install, core, nav, calls } = start({
        saved: jwt(),
        backend: (call) => (userOf(call) === USER_ID ? riding(call) : idle(call)),
      });
      install();
      const [search] = calls;

      reopen(core, how);
      await settle();

      expect(userOf(search)).toBe(USER_ID);
      expect(search.init.signal?.aborted).toBe(true);
      expect(core.activeTrip.known()).toEqual({ kind: 'none' });
      expect(nav()).not.toContain('Mi viaje');
    });

    it('the active trip of the previous person is gone at once', async () => {
      const { install, core, nav } = start({ saved: jwt(), backend: riding });
      install();
      await settle();
      expect(nav()).toContain('Mi viaje');

      reopen(core, how);

      expect(nav()).not.toContain('Mi viaje');
    });

    it('an idempotency key left in doubt is not reused by the next person', async () => {
      const { install, core } = start({ saved: jwt() });
      install();
      const keys: string[] = [];
      const reserve = (key: string) => {
        keys.push(key);
        return keys.length === 1 ? Promise.reject(ApiError.network('c', 'timeout')) : Promise.resolve('done');
      };
      await expect(core.actions.run({ name: 'reserve' }, reserve)).rejects.toThrow(ApiError);

      reopen(core, how);
      await core.actions.run({ name: 'reserve' }, reserve);

      expect(new Set(keys).size).toBe(2);
    });

    it('the zones are asked for again, with the new session', async () => {
      const { install, core, calls } = start({ saved: jwt(), backend: () => json(200, { items: [], nextCursor: null }) });
      install();
      await core.zones.all();

      reopen(core, how);
      await core.zones.all();

      expect(calls.filter(({ url }) => url.startsWith('/api/zones')).map(userOf)).toEqual([USER_ID, NEXT_USER]);
    });
  });

  it.each(['after closing', 'over the open one'] as const)('the notices of the previous person go away (%s)', async (how) => {
    const { install, core, root } = start({ saved: jwt() });
    install();
    core.notifier.error(new UserFacingError('Algo de la persona anterior'));

    reopen(core, how);
    await settle();

    expect(root.textContent).not.toContain('Algo de la persona anterior');
  });

  it('closing the last notice takes the focus to the heading of the screen', async () => {
    const { install, core, root } = start({ saved: jwt() });
    install();
    await settle();
    core.notifier.error(new UserFacingError('Fallo'));
    const close = root.querySelector<HTMLButtonElement>('.notice button');

    close?.focus();
    close?.click();

    expect(document.activeElement).toBe(root.querySelector('main h1'));
  });

  it('a bug while looking for the trip reaches the console, unlike a service that is down', async () => {
    const logged = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    const bug = new TypeError('x is undefined');

    start({ saved: jwt(), backend: () => problem(400, 'validation') }).install();
    await settle();
    expect(logged).not.toHaveBeenCalled();
    const broken = start({ saved: jwt() });
    broken.core.activeTrip.current = () => Promise.reject(bug);
    broken.install();
    await settle();

    expect(logged.mock.calls).toEqual([[bug]]);
    logged.mockRestore();
  });
});

describe('browser platform', () => {
  it('keeps the token in sessionStorage and the closure mark in localStorage', () => {
    const storage = () => {
      const values = new Map<string, string>();
      return {
        values,
        getItem: (key: string) => values.get(key) ?? null,
        setItem: (key: string, value: string) => void values.set(key, value),
        removeItem: (key: string) => void values.delete(key),
      };
    };
    const [tab, device] = [storage(), storage()];
    const page = { sessionStorage: tab, localStorage: device, navigator: {} } as unknown as Window;
    const platform = browserPlatform(page, new FakeAddressBar());

    platform.tokens.save('the-token');
    platform.closureMarks.mark(USER_ID);

    expect([...tab.values.values()]).toEqual(['the-token']);
    expect([...device.values.keys()]).toEqual([`urbanmove.user.closure.${USER_ID}`]);
  });

  it('offers the location that the browser gives', async () => {
    const getCurrentPosition = (found: PositionCallback) => found({ coords: { latitude: 28.1, longitude: -15.4 } } as GeolocationPosition);
    const page = { navigator: { geolocation: { getCurrentPosition } } } as unknown as Window;

    await expect(browserPlatform(page, new FakeAddressBar()).locator.locate()).resolves.toEqual({ lat: 28.1, lon: -15.4 });
  });
});
