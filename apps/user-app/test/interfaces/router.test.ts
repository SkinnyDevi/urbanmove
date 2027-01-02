/** Router: direcciones, guardas de sesión, ciclo de vida de cada pantalla y foco. */
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { SessionManager } from '../../src/application/sessionManager';
import { h } from '../../src/interfaces/ui/dom';
import { BrowserAddressBar, Router, type SessionGuard } from '../../src/interfaces/ui/router';
import { links, matchRoute, parseHash, PATHS, type Route, type ScreenContext, type SignedInContext } from '../../src/interfaces/ui/routes';
import { FakeAddressBar, ManualTime, settle } from '../doubles';
import { jwt, USER_ID } from '../fixtures';

const signedIn = (path: string, render: (context: SignedInContext) => HTMLElement = () => h('p', {}, path)): Route => ({
  path,
  title: `Pantalla ${path}`,
  access: 'signed-in',
  render,
});
const publicRoute = (path: string): Route => ({ path, title: `Pantalla ${path}`, access: 'public', render: () => h('p', {}, path) });

describe('addresses', () => {
  it.each([
    ['', '/', ''],
    ['#', '/', ''],
    ['#/', '/', ''],
    ['#perfil', '/perfil', ''],
    ['#/perfil/', '/perfil', ''],
    ['#/incidencias/nueva?vehiculo=veh-1', '/incidencias/nueva', 'vehiculo=veh-1'],
    ['#/x?a=1?2', '/x', 'a=1%3F2'],
  ])('reads %s', (hash, path, query) => {
    const address = parseHash(hash);

    expect([address.path, address.query.toString()]).toEqual([path, query]);
  });

  it('every link leads to its own route', () => {
    const routes = Object.values(PATHS).map((path) => signedIn(path));
    const linkTo = links as Record<string, (id: string) => string>;

    for (const [name, path] of Object.entries(PATHS)) {
      expect(matchRoute(routes, parseHash(linkTo[name]('an-id')).path)?.route.path, name).toBe(path);
    }
  });

  it('"nueva" is not the id of an incident, whatever the order of registration', () => {
    const routes = [signedIn(PATHS.incidentDetail), signedIn(PATHS.newIncident)];

    for (const ordered of [routes, [...routes].reverse()]) {
      expect(matchRoute(ordered, '/incidencias/nueva')?.route.path).toBe(PATHS.newIncident);
      expect(matchRoute(ordered, '/incidencias/inc-1')).toMatchObject({ route: { path: PATHS.incidentDetail }, params: { id: 'inc-1' } });
    }
  });

  it('parameters survive the round trip, and a malformed % does not throw', () => {
    const routes = [signedIn(PATHS.rideDetail)];
    const idOf = (hash: string) => matchRoute(routes, parseHash(hash).path)?.params.id;

    for (const id of ['ride-1', 'a/b?c#d', '100%', "$&$'"]) {
      expect(idOf(links.rideDetail(id))).toBe(id);
    }
    expect(idOf('#/historial/viajes/%E0%A4%A')).toBe('%E0%A4%A');
    expect(idOf('#/historial/viajes/v1.2')).toBe('v1.2');
    expect(parseHash(links.newIncident('veh 1&x=2')).query.get('vehiculo')).toBe('veh 1&x=2');
    expect(links.newIncident()).toBe('#/incidencias/nueva');
  });

  it.each(['.', '..', '%2e%2e', '%2E'])('%s is not a parameter: in the path of a request it would climb to another one', (id) => {
    expect(matchRoute([signedIn(PATHS.rideDetail)], `/historial/viajes/${id}`)).toBeNull();
  });
});

describe('router', () => {
  let outlet: HTMLElement;

  beforeEach(() => {
    outlet = h('main', {});
    document.body.replaceChildren(outlet);
    document.title = '';
  });

  interface Start {
    at?: string;
    open?: boolean;
    routes?: Route[];
    guards?: SessionGuard[];
  }

  /** Arranca el router y deja que el navegador falso avise de las redirecciones. */
  async function start({ at = '#/perfil', open = true, routes = [], guards = [] }: Start = {}) {
    const address = new FakeAddressBar(at);
    const time = new ManualTime();
    const session = new SessionManager({ tokens: { load: () => null, save: () => undefined, clear: () => undefined }, clock: time, scheduler: time });
    if (open) {
      session.open(jwt());
    }
    const shown: string[] = [];
    const extra = new Set(routes.map((route) => route.path));
    const basic = [signedIn(PATHS.home), publicRoute(PATHS.login), publicRoute(PATHS.register), signedIn(PATHS.profile), signedIn(PATHS.history)];
    new Router({
      routes: [...basic.filter((route) => !extra.has(route.path)), ...routes],
      guards,
      address,
      session,
      outlet,
      onShown: (path) => shown.push(path),
    }).start();
    await settle();
    return { address, session, shown };
  }

  it('paints the screen under its heading, with the title of the page', async () => {
    const { shown } = await start();

    expect(outlet.innerHTML).toBe('<h1 tabindex="-1">Pantalla /perfil</h1><p>/perfil</p>');
    expect(document.title).toBe('Pantalla /perfil · UrbanMove');
    expect(shown).toEqual(['/perfil']);
  });

  it('moves the focus to the heading when the screen changes, but not on the first one', async () => {
    const { address } = await start();
    expect(document.activeElement).toBe(document.body);

    address.goTo(links.history());
    await settle();

    expect(document.activeElement).toBe(outlet.querySelector('h1'));
    expect(document.activeElement?.textContent).toBe('Pantalla /historial');
  });

  it('gives the screen its parameters, its query and the session', async () => {
    let received: SignedInContext | undefined;
    const detail = signedIn(PATHS.rideDetail, (context) => ((received = context), h('p', {})));

    await start({ at: '#/historial/viajes/ride-1?desde=perfil', routes: [detail] });

    expect(received?.params).toEqual({ id: 'ride-1' });
    expect(received?.query.get('desde')).toBe('perfil');
    expect(received?.session.userId).toBe(USER_ID);
  });

  it('an unknown address says so and offers the way home', async () => {
    await start({ at: '#/nada' });

    expect(outlet.querySelector('h1')?.textContent).toBe('Página no encontrada');
    expect(outlet.querySelector('a')?.getAttribute('href')).toBe('#/');
  });

  it('does not accept two screens for the same address', async () => {
    await expect(start({ routes: [signedIn('/x'), signedIn('/x')] })).rejects.toThrow('/x');
  });

  describe('session', () => {
    it.each([
      ['a deep link', '#/historial?a=1', '#/historial?a=1'],
      ['the address of the app without a hash', '', '#/'],
    ])('without one, sends to the login and afterwards back to %s', async (_name, at, back) => {
      const { address, session } = await start({ at, open: false });
      expect(address.history).toEqual(['#/entrar']);
      expect(outlet.textContent).toContain('/entrar');

      session.open(jwt());
      await settle();

      expect(address.history).toEqual([back]);
      expect(outlet.textContent).not.toContain('/entrar');
    });

    it('with one, the public screens lead to the home', async () => {
      expect((await start({ at: '#/entrar' })).address.read()).toBe('#/');
      expect((await start({ at: '#/registro' })).address.read()).toBe('#/');
    });

    it('a login screen that also goes home does not lose where the user was going', async () => {
      let login: ScreenContext | undefined;
      const entrance: Route = { ...publicRoute(PATHS.login), access: 'public', render: (context) => ((login = context), h('p', {})) };
      const { address, session } = await start({ at: '#/historial', open: false, routes: [entrance] });

      session.open(jwt());
      login?.navigation.goTo(links.home());
      await settle();

      expect(address.read()).toBe('#/historial');
    });

    it('expired, it asks to log in and then returns the same person to the same screen', async () => {
      const { address, session } = await start();

      session.close('expired');
      await settle();
      expect(address.read()).toBe('#/entrar');
      session.open(jwt());
      await settle();

      expect(address.read()).toBe('#/perfil');
    });

    it('expired, another person starts at the home and not at the screen of the previous one', async () => {
      const { address, session } = await start({ at: '#/historial' });

      session.close('expired');
      await settle();
      session.open(jwt({ sub: 'usr-0008' }));
      await settle();

      expect(address.read()).toBe('#/');
    });

    it.each([
      ['another person', 'expired', 'usr-0008', '#/'],
      ['another person', 'logout', 'usr-0008', '#/'],
      ['the same person', 'expired', USER_ID, '#/historial'],
    ] as const)('an address reached with Back after the session ended is only for its owner (%s, %s)', async (_name, reason, sub, expected) => {
      const { address, session } = await start();
      session.close(reason);
      await settle();

      address.goTo(links.history());
      await settle();
      expect(address.read()).toBe('#/entrar');
      session.open(jwt({ sub }));
      await settle();

      expect(address.read()).toBe(expected);
    });

    it('the last person is the last one who logged in, not the one of the start', async () => {
      const { address, session } = await start();
      session.open(jwt({ sub: 'usr-0008' }));
      session.close('expired');
      await settle();

      address.goTo(links.history());
      await settle();
      session.open(jwt());
      await settle();

      expect(address.read()).toBe('#/');
    });

    it('closed when the address is already the one of the login, shows it at once', async () => {
      const { address, session } = await start();

      address.goTo(links.login());
      session.close('logout');

      expect(outlet.textContent).toContain('/entrar');
    });

    it('returns only once to where the user was going', async () => {
      const { address, session } = await start({ at: '#/historial', open: false });
      session.open(jwt());
      await settle();

      address.goTo(links.login());
      await settle();

      expect(address.read()).toBe('#/');
    });

    it.each(['logout', 'account-closed'] as const)('after %s the next login starts at the home', async (reason) => {
      const { address, session } = await start();

      session.close(reason);
      await settle();
      expect(address.read()).toBe('#/entrar');
      session.open(jwt());
      await settle();

      expect(address.read()).toBe('#/');
    });

    it('a guard knows which screen is asked for, whatever its parameters', async () => {
      const asked: string[] = [];
      const guard: SessionGuard = (_session, requested) => {
        asked.push(requested);
        return requested === PATHS.rideDetail ? null : links.profile();
      };

      const { address } = await start({ at: links.rideDetail('ride-0456'), routes: [signedIn(PATHS.rideDetail)], guards: [guard] });

      expect(address.read()).toBe('#/historial/viajes/ride-0456');
      expect(asked).toEqual(['/historial/viajes/:id']);
    });

    it('a guard can hold the user on a screen until something is finished', async () => {
      let unfinished = true;
      const { address } = await start({ at: '#/historial', guards: [() => null, () => (unfinished ? links.profile() : null)] });
      expect(address.read()).toBe('#/perfil');

      address.goTo(links.history());
      await settle();
      expect(address.read()).toBe('#/perfil');
      unfinished = false;
      address.goTo(links.history());
      await settle();

      expect(address.read()).toBe('#/historial');
    });

    it.each([
      ['public', links.login()],
      ['unknown', '#/nada'],
    ])('a guard that leads to a %s screen is an error, not an endless loop', async (_name, link) => {
      await expect(start({ guards: [() => link] })).rejects.toThrow(`A guard leads to ${link}`);
    });
  });

  describe('life of a screen', () => {
    it('its signal is aborted when it is left, when it is reopened and when the session closes', async () => {
      const signals: AbortSignal[] = [];
      const history = signedIn(PATHS.history, ({ signal }) => (signals.push(signal), h('p', {})));
      const { address, session } = await start({ at: '#/historial', routes: [history] });
      expect(signals[0].aborted).toBe(false);

      address.goTo(links.profile());
      await settle();
      expect(signals[0].aborted).toBe(true);
      address.goTo(links.history());
      await settle();
      address.goTo('#/historial?pagina=2');
      await settle();
      expect(signals.map((signal) => signal.aborted)).toEqual([true, true, false]);
      session.close('logout');

      expect(signals[2].aborted).toBe(true);
    });

    it('an old screen that finishes late can neither paint over the new one nor navigate', async () => {
      let finish: () => void = () => undefined;
      const slow = signedIn(PATHS.history, ({ navigation }) => {
        const element = h('p', {}, 'Cargando…');
        void new Promise<void>((resolve) => (finish = resolve)).then(() => {
          element.textContent = 'Datos antiguos';
          navigation.goTo(links.home());
          navigation.replaceWith(links.home());
        });
        return element;
      });
      const { address } = await start({ at: '#/historial', routes: [slow] });

      address.goTo(links.profile());
      await settle();
      finish();
      await settle();

      expect(address.read()).toBe('#/perfil');
      expect(outlet.textContent).toBe('Pantalla /perfil/perfil');
    });

    it('a screen can redirect while it is being built, without being painted', async () => {
      const landing = signedIn(PATHS.home, ({ navigation }) => {
        navigation.replaceWith(links.history());
        return h('p', {}, 'landing');
      });

      const started = start({ at: '#/', routes: [landing] });
      expect(outlet.textContent).toBe('');
      const { address, shown } = await started;

      expect(address.history).toEqual(['#/historial']);
      expect(shown).toEqual(['/historial']);
    });

    it('once it asks to navigate it is over: it is aborted and cannot navigate again', async () => {
      const contexts: SignedInContext[] = [];
      const history = signedIn(PATHS.history, (context) => (contexts.push(context), h('p', {})));
      const { address } = await start({ at: '#/historial', routes: [history] });

      contexts[0].navigation.goTo(links.profile());
      expect(contexts[0].signal.aborted).toBe(true);
      contexts[0].navigation.goTo(links.home());
      await settle();

      expect(address.history).toEqual(['#/historial', '#/perfil']);
    });

    it.each(['goTo', 'replaceWith'] as const)('%s to the address it already has leaves it alive', async (move) => {
      const contexts: SignedInContext[] = [];
      const history = signedIn(PATHS.history, (context) => (contexts.push(context), h('p', {}, 'Datos')));
      await start({ at: '#/historial', routes: [history] });

      contexts[0].navigation[move](links.history());
      await settle();

      expect(contexts).toHaveLength(1);
      expect(contexts[0].signal.aborted).toBe(false);
      expect(outlet.textContent).toContain('Datos');
    });

    it('is painted again if the user comes back to it before the browser tells that it was left', async () => {
      const contexts: SignedInContext[] = [];
      const history = signedIn(PATHS.history, (context) => (contexts.push(context), h('p', {}, 'Datos')));
      const { address } = await start({ at: '#/historial', routes: [history] });

      contexts[0].navigation.goTo(links.profile());
      address.goTo(links.history());
      await settle();

      expect(contexts).toHaveLength(2);
      expect(outlet.textContent).toContain('Datos');
    });

    it('two changes of address in a row show the last one, once', async () => {
      const { address, shown } = await start();

      address.goTo(links.home());
      address.goTo(links.history());
      await settle();

      expect(shown).toEqual(['/perfil', '/historial']);
    });

    it('closing the session removes its data from the page at once', async () => {
      const secret = signedIn(PATHS.history, () => h('p', {}, 'Datos personales'));
      const { session } = await start({ at: '#/historial', routes: [secret] });

      session.close('rejected');

      expect(outlet.textContent).toBe('');
    });

    it('that fails while it is being built says so under its title, and the error reaches the console', async () => {
      const logged = vi.spyOn(console, 'error').mockImplementation(() => undefined);
      const bug = new TypeError('x is undefined');
      let left: AbortSignal | undefined;
      const broken = signedIn(PATHS.history, ({ signal }) => {
        left = signal;
        throw bug;
      });

      const { address } = await start({ at: '#/historial', routes: [broken] });

      expect(outlet.querySelector('h1')?.textContent).toBe('Pantalla /historial');
      expect(outlet.textContent).toContain('No se ha podido abrir esta pantalla');
      expect(outlet.querySelector('a')?.getAttribute('href')).toBe('#/');
      expect(left?.aborted).toBe(true);
      expect(logged).toHaveBeenCalledWith(bug);
      logged.mockRestore();
      address.goTo(links.profile());
      await settle();
      expect(outlet.textContent).toBe('Pantalla /perfil/perfil');
    });
  });
});

describe('browser address bar', () => {
  it('reads and changes the hash of the page, and tells when it changes', async () => {
    const address = new BrowserAddressBar(window);
    let changed: () => void = () => undefined;
    address.onChange(() => changed());
    const change = () => new Promise<void>((resolve) => (changed = resolve));
    const entries = history.length;

    address.goTo(links.profile());
    await change();
    expect(address.read()).toBe('#/perfil');
    address.replaceWith(links.history());
    await change();

    expect(address.read()).toBe('#/historial');
    expect(history.length).toBe(entries + 1);
  });
});
