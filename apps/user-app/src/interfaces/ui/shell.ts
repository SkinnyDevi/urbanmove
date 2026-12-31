/** Marco de la app: cabecera, navegación principal, avisos y hueco donde el router pinta cada pantalla. */
import type { CurrentTrip } from '../../application/activeTrip';
import { h, type Link } from './dom';
import { links, PATHS } from './routes';

const TRIP_LINK: Record<CurrentTrip['kind'], { label: string; link: Link } | null> = {
  riding: { label: 'Mi viaje', link: links.ride() },
  reserved: { label: 'Mi reserva', link: links.reservation() },
  none: null,
};

export class Shell {
  readonly element: HTMLElement;
  /** Donde el router pinta la pantalla actual. */
  readonly outlet = h('main', { class: 'content' });
  private readonly tripLink = h('a', {});
  private readonly tripItem = h('li', { hidden: true }, this.tripLink);
  private readonly nav = h(
    'nav',
    { class: 'main-nav', 'aria-label': 'Principal', hidden: true },
    h(
      'ul',
      {},
      navItem(links.vehicles(), 'Vehículos'),
      this.tripItem,
      navItem(links.history(), 'Historial'),
      navItem(links.incidents(), 'Incidencias'),
      navItem(links.profile(), 'Perfil'),
    ),
  );
  private readonly logout: HTMLButtonElement;
  private path: string = PATHS.home;

  constructor(notices: HTMLElement, onLogout: () => void) {
    this.logout = h('button', { type: 'button', class: 'link', hidden: true, onclick: onLogout }, 'Salir');
    this.element = h(
      'div',
      { class: 'app' },
      h('header', { class: 'topbar' }, h('a', { class: 'brand', href: links.home() }, 'UrbanMove'), this.logout),
      this.nav,
      notices,
      this.outlet,
    );
  }

  /** Sin desplazar la página: quien cierra un aviso a mitad de una lista sigue donde estaba. */
  focusHeading(): void {
    this.outlet.querySelector('h1')?.focus({ preventScroll: true });
  }

  showSignedIn(signedIn: boolean): void {
    this.nav.hidden = !signedIn;
    this.logout.hidden = !signedIn;
  }

  showTrip(trip: CurrentTrip): void {
    const target = TRIP_LINK[trip.kind];
    this.tripItem.hidden = target === null;
    this.tripLink.textContent = target?.label ?? '';
    if (target) {
      this.tripLink.setAttribute('href', target.link);
    } else {
      this.tripLink.removeAttribute('href');
    }
    this.markCurrent(this.path);
  }

  /** Marca el apartado de la pantalla actual, también en sus páginas de detalle. */
  markCurrent(path: string): void {
    this.path = path;
    for (const link of this.nav.querySelectorAll('a')) {
      const section = link.getAttribute('href')?.slice(1);
      if (path === section || path.startsWith(`${section}/`)) {
        link.setAttribute('aria-current', 'page');
      } else {
        link.removeAttribute('aria-current');
      }
    }
  }
}

function navItem(link: Link, label: string): HTMLLIElement {
  return h('li', {}, h('a', { href: link }, label));
}
