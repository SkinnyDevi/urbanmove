/** Router: direcciones, guardas de sesión, ciclo de vida de cada pantalla y foco. */
import { beforeEach, describe, expect, it } from 'vitest';
import { SessionManager } from '../../src/application/sessionManager';
import { h } from '../../src/interfaces/ui/dom';
import { BrowserAddressBar, Router, type SessionGuard } from '../../src/interfaces/ui/router';
import { links, matchRoute, parseHash, PATHS, type Route, type SignedInContext } from '../../src/interfaces/ui/routes';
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
    expect(parseHash(links.newIncident('veh 1&x=2')).query.get('vehiculo')).toBe('veh 1&x=2');
    expect(links.newIncident()).toBe('#/incidencias/nueva');
  });
});

describe('router', () => {
  let outlet: HTMLElement;

  beforeEach(() => {
    outlet = h('main', {});
    document.body.replaceChildren(outlet);
    document.title = '';
  });

  function start({
    at = '#/perfil',
    open = true,
    routes = [],
    guards = [],
  }: { at?: string; open?: boolean; routes?: Route[]; guards?: SessionGuard[] } = {}) {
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
    return { address, session, shown };
  }

  it('paints the screen under its heading, with the title of the page', () => {
    const { shown } = start();

    expect(outlet.innerHTML).toBe('<h1 tabindex="-1">Pantalla /perfil</h1><p>/perfil</p>');
    expect(document.title).toBe('Pantalla /perfil · UrbanMove');
    expect(shown).toEqual(['/perfil']);
  });

  it('moves the focus to the heading when the screen changes, but not on the first one', () => {
    const { address } = start();
    expect(document.activeElement).toBe(document.body);

    address.goTo(links.history());

    expect(document.activeElement).toBe(outlet.querySelector('h1'));
    expect(document.activeElement?.textContent).toBe('Pantalla /historial');
  });

  it('gives the screen its parameters, its query and the session', () => {
    let received: SignedInContext | undefined;
    const detail = signedIn(PATHS.rideDetail, (context) => ((received = context), h('p', {})));

    start({ at: '#/historial/viajes/ride-1?desde=perfil', routes: [detail] });

    expect(received?.params).toEqual({ id: 'ride-1' });
    expect(received?.query.get('desde')).toBe('perfil');
    expect(received?.session.userId).toBe(USER_ID);
  });

  it('an unknown address says so and offers the way home', () => {
    start({ at: '#/nada' });

    expect(outlet.querySelector('h1')?.textContent).toBe('Página no encontrada');
    expect(outlet.querySelector('a')?.getAttribute('href')).toBe('#/');
  });

  it('does not accept two screens for the same address', () => {
    expect(() => start({ routes: [signedIn('/x'), signedIn('/x')] })).toThrow('/x');
  });

  describe('session', () => {
    it('without one, sends to the login and afterwards back to where the user was going', () => {
      const { address, session } = start({ at: '#/historial?a=1', open: false });
      expect(address.history).toEqual(['#/entrar']);

      session.open(jwt());

      expect(address.history).toEqual(['#/historial?a=1']);
      expect(outlet.textContent).toContain('/historial');
    });

    it('with one, the public screens lead to the home', () => {
      expect(start({ at: '#/entrar' }).address.read()).toBe('#/');
      expect(start({ at: '#/registro' }).address.read()).toBe('#/');
    });

    it('expired, it asks to log in and then returns to the same screen', () => {
      const { address, session } = start();

      session.close('expired');
      expect(address.read()).toBe('#/entrar');
      session.open(jwt());

      expect(address.read()).toBe('#/perfil');
    });

    it.each(['logout', 'account-closed'] as const)('after %s the next login starts at the home', (reason) => {
      const { address, session } = start();

      session.close(reason);
      expect(address.read()).toBe('#/entrar');
      session.open(jwt());

      expect(address.read()).toBe('#/');
    });

    it('a guard can hold the user on a screen until something is finished', () => {
      let unfinished = true;
      const { address } = start({ at: '#/historial', guards: [() => null, () => (unfinished ? links.profile() : null)] });
      expect(address.read()).toBe('#/perfil');

      address.goTo(links.history());
      expect(address.read()).toBe('#/perfil');
      unfinished = false;
      address.goTo(links.history());

      expect(address.read()).toBe('#/historial');
    });
  });

  describe('life of a screen', () => {
    it('its signal is aborted when it is left, when it is reopened and when the session closes', () => {
      const signals: AbortSignal[] = [];
      const history = signedIn(PATHS.history, ({ signal }) => (signals.push(signal), h('p', {})));
      const { address, session } = start({ at: '#/historial', routes: [history] });
      expect(signals[0].aborted).toBe(false);

      address.goTo(links.profile());
      expect(signals[0].aborted).toBe(true);
      address.goTo(links.history());
      address.goTo('#/historial?pagina=2');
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
      const { address } = start({ at: '#/historial', routes: [slow] });

      address.goTo(links.profile());
      finish();
      await settle();

      expect(address.read()).toBe('#/perfil');
      expect(outlet.textContent).toBe('Pantalla /perfil/perfil');
    });

    it('a screen can redirect while it is being built, without being painted', () => {
      const landing = signedIn(PATHS.home, ({ navigation }) => {
        navigation.replaceWith(links.history());
        return h('p', {}, 'landing');
      });

      const { address, shown } = start({ at: '#/', routes: [landing] });

      expect(address.history).toEqual(['#/historial']);
      expect(shown).toEqual(['/historial']);
      expect(outlet.textContent).not.toContain('landing');
    });

    it('closing the session removes its data from the page at once', () => {
      const secret = signedIn(PATHS.history, () => h('p', {}, 'Datos personales'));
      const { session } = start({ at: '#/historial', routes: [secret] });

      session.close('rejected');

      expect(outlet.textContent).not.toContain('Datos personales');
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
