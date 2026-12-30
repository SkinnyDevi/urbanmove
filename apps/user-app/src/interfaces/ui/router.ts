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

/**
 * Obliga a pasar por una pantalla con sesión (p. ej. terminar una baja a medias): devuelve su enlace, o null para seguir.
 * `requested` es la pantalla que se pide, como está en PATHS, por si alguna se puede usar igualmente.
 */
export type SessionGuard = (session: Session, requested: string) => string | null;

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

/** Pantalla a la que volver tras la entrada. */
interface Destination {
  link: string;
  /** Última persona que tuvo sesión en la pestaña; null si no ha habido ninguna, y entonces vale para cualquiera. */
  userId: string | null;
}

export class Router {
  private leaving = new AbortController();
  /** Dirección de la pantalla que está viva; null desde que se deja hasta que se pinta la siguiente. */
  private shownAddress: string | null = null;
  private shownBefore = false;
  private returnTo: Destination | null = null;
  /** Se conserva al cerrar la sesión: con el botón Atrás se puede volver después a las direcciones de esa persona. */
  private lastUserId: string | null = null;

  constructor(private readonly options: RouterOptions) {
    const paths = options.routes.map((route) => route.path);
    const repeated = paths.find((path, index) => paths.indexOf(path) !== index);
    if (repeated !== undefined) {
      throw new Error(`Two screens are registered for ${repeated}`);
    }
  }

  start(): void {
    this.options.address.onChange(() => this.onAddressChange());
    this.lastUserId = this.options.session.current()?.userId ?? null;
    this.options.session.subscribe((change) => this.onSessionChange(change));
    this.resolve();
  }

  /** El navegador avisa una vez por cada cambio, aunque la pantalla de la última dirección ya esté puesta. */
  private onAddressChange(): void {
    if (this.options.address.read() !== this.shownAddress) {
      this.resolve();
    }
  }

  private onSessionChange(change: SessionChange): void {
    if (change.kind === 'opened') {
      this.lastUserId = change.session.userId;
    } else {
      this.leave();
      this.returnTo = null;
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
    if (match?.route.access === 'signed-in' && !session) {
      this.returnTo = { link: this.options.address.read() || links.home(), userId: this.lastUserId };
    }
    const redirection = match && this.redirectionFor(match.route, address.path, session);
    if (redirection) {
      this.redirect(redirection);
      return;
    }
    this.show(match ?? { route: NOT_FOUND, params: {} }, address, session);
  }

  private redirectionFor(route: Route, path: string, session: Session | null): string | null {
    if (!session) {
      return route.access === 'signed-in' ? links.login() : null;
    }
    if (route.access === 'public') {
      return this.takeReturnTo(session);
    }
    const required = this.options.guards.map((guard) => guard(session, route.path)).find((link) => link !== null);
    if (required === undefined) {
      return null;
    }
    const target = parseHash(required).path;
    if (matchRoute(this.options.routes, target)?.route.access !== 'signed-in') {
      throw new Error(`A guard leads to ${required}, which is not a screen with a session`);
    }
    return target === path ? null : required;
  }

  private takeReturnTo(session: Session): string {
    const destination = this.returnTo;
    this.returnTo = null;
    return destination && (destination.userId ?? session.userId) === session.userId ? destination.link : links.home();
  }

  private redirect(link: string): void {
    if (!this.move(link, 'replaceWith')) {
      this.resolve();
    }
  }

  /**
   * Cambia la dirección y deja la pantalla actual, porque el navegador tarda en avisar y entretanto podría pintarse o
   * volver a navegar. Si la dirección ya era esa el navegador no avisará nunca: la pantalla sigue viva y devuelve false.
   */
  private move(link: string, how: keyof Navigation): boolean {
    const { address } = this.options;
    const before = address.read();
    address[how](link);
    if (address.read() === before) {
      return false;
    }
    this.leave();
    return true;
  }

  private show({ route, params }: RouteMatch, { path, query }: Address, session: Session | null): void {
    this.leave();
    const { signal } = this.leaving;
    const context: ScreenContext = { params, query, signal, navigation: this.navigationWhile(signal) };
    const content = render(route, context, session);
    // La propia pantalla puede haber redirigido mientras se construía.
    if (signal.aborted) {
      return;
    }
    if (content === null) {
      this.leaving.abort();
    }
    const heading = h('h1', { tabindex: -1 }, route.title);
    this.options.outlet.replaceChildren(heading, content ?? brokenScreen());
    document.title = `${route.title} · UrbanMove`;
    this.shownAddress = this.options.address.read();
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
    this.shownAddress = null;
    this.options.outlet.replaceChildren();
  }

  private navigationWhile(signal: AbortSignal): Navigation {
    return {
      goTo: (link) => void (signal.aborted || this.move(link, 'goTo')),
      replaceWith: (link) => void (signal.aborted || this.move(link, 'replaceWith')),
    };
  }
}

/** null si la pantalla falla al construirse: es un error de programación, así que se deja en la consola. */
function render(route: Route, context: ScreenContext, session: Session | null): HTMLElement | null {
  try {
    if (route.access === 'public') {
      return route.render(context);
    }
    return session && route.render({ ...context, session });
  } catch (error) {
    console.error(error);
    return null;
  }
}

function brokenScreen(): HTMLElement {
  return h('p', {}, 'No se ha podido abrir esta pantalla. ', h('a', { href: links.home() }, 'Ir al inicio'));
}
