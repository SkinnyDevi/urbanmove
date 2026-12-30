/** Router de `#`: decide qué pantalla toca según la dirección y la sesión, y controla su ciclo de vida. */
import type { SessionChange, SessionManager } from '../../application/sessionManager';
import type { Session } from '../../domain/session';
import { h } from './dom';
import { links, matchRoute, parseHash, type Address, type Navigation, type Route, type RouteMatch, type ScreenContext } from './routes';

/** Dirección de la página: en el navegador, `BrowserAddressBar`; en los tests, una falsa. */
export interface AddressBar extends Navigation {
  read(): string;
  onChange(listener: () => void): void;
}

/** Obliga a pasar por una pantalla con sesión (p. ej. terminar una baja a medias): devuelve su enlace, o null para seguir. */
export type SessionGuard = (session: Session) => string | null;

export interface RouterOptions {
  routes: readonly Route[];
  guards: readonly SessionGuard[];
  address: AddressBar;
  session: Pick<SessionManager, 'current' | 'subscribe'>;
  /** Contenedor donde se pinta cada pantalla. */
  outlet: HTMLElement;
  onShown(path: string): void;
}

const NOT_FOUND: Route = {
  path: '',
  title: 'Página no encontrada',
  access: 'public',
  render: () => h('p', {}, 'Esta dirección no existe. ', h('a', { href: links.home() }, 'Ir al inicio')),
};

export class BrowserAddressBar implements AddressBar {
  constructor(private readonly page: Window) {}

  read(): string {
    return this.page.location.hash;
  }

  goTo(link: string): void {
    this.page.location.hash = link;
  }

  replaceWith(link: string): void {
    this.page.location.replace(link);
  }

  onChange(listener: () => void): void {
    this.page.addEventListener('hashchange', listener);
  }
}

export class Router {
  private leaving = new AbortController();
  private shownBefore = false;
  /** Adónde quería ir quien tuvo que pasar antes por la entrada. */
  private returnTo: string | null = null;

  constructor(private readonly options: RouterOptions) {
    const paths = options.routes.map((route) => route.path);
    const repeated = paths.find((path, index) => paths.indexOf(path) !== index);
    if (repeated !== undefined) {
      throw new Error(`Two screens are registered for ${repeated}`);
    }
  }

  start(): void {
    this.options.address.onChange(() => this.resolve());
    this.options.session.subscribe((change) => this.onSessionChange(change));
    this.resolve();
  }

  private onSessionChange(change: SessionChange): void {
    if (change.kind === 'closed') {
      this.leave();
      if (change.reason === 'logout' || change.reason === 'account-closed') {
        this.redirect(links.login());
        return;
      }
    }
    this.resolve();
  }

  private resolve(): void {
    const address = parseHash(this.options.address.read());
    const match = matchRoute(this.options.routes, address.path);
    const session = this.options.session.current();
    const redirection = match && this.redirectionFor(match.route, address.path, session);
    if (redirection) {
      this.redirect(redirection);
      return;
    }
    this.show(match ?? { route: NOT_FOUND, params: {} }, address, session);
  }

  private redirectionFor(route: Route, path: string, session: Session | null): string | null {
    if (route.access === 'signed-in' && !session) {
      this.returnTo = this.options.address.read();
      return links.login();
    }
    if (route.access === 'public' && session) {
      const target = this.returnTo ?? links.home();
      this.returnTo = null;
      return target;
    }
    const required = session && this.options.guards.map((guard) => guard(session)).find((link) => link !== null);
    return required && parseHash(required).path !== path ? required : null;
  }

  private redirect(link: string): void {
    if (this.options.address.read() === link) {
      this.resolve();
    } else {
      this.options.address.replaceWith(link);
    }
  }

  private show({ route, params }: RouteMatch, { path, query }: Address, session: Session | null): void {
    this.leave();
    const { signal } = this.leaving;
    const context: ScreenContext = { params, query, signal, navigation: this.navigationWhile(signal) };
    const content = route.access === 'signed-in' ? session && route.render({ ...context, session }) : route.render(context);
    // La propia pantalla puede haber redirigido mientras se construía.
    if (signal.aborted || !content) {
      return;
    }
    const heading = h('h1', { tabindex: -1 }, route.title);
    this.options.outlet.replaceChildren(heading, content);
    document.title = `${route.title} · UrbanMove`;
    this.options.onShown(path);
    if (this.shownBefore) {
      heading.focus();
    }
    this.shownBefore = true;
  }

  /** Aborta la pantalla actual y la quita, para que no se vean datos de una sesión cerrada. */
  private leave(): void {
    this.leaving.abort();
    this.leaving = new AbortController();
    this.options.outlet.replaceChildren();
  }

  private navigationWhile(signal: AbortSignal): Navigation {
    const { address } = this.options;
    return {
      goTo: (link) => void (signal.aborted || address.goTo(link)),
      replaceWith: (link) => void (signal.aborted || address.replaceWith(link)),
    };
  }
}
