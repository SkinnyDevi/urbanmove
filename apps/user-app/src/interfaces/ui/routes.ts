/** Rutas de la app: direcciones, enlaces de una pantalla a otra (sin importarla) y qué debe aportar cada pantalla. */
import type { Session } from '../../domain/session';
import type { Link } from './dom';

/** Dirección de cada pantalla sin la `#`, agrupadas por la feature que la registra; un tramo con `:` es un parámetro. */
export const PATHS = {
  // tripFeature: vehículos, reserva y viaje. La de inicio lleva a lo que esté en marcha.
  home: '/',
  vehicles: '/vehiculos',
  reservation: '/reserva',
  ride: '/viaje',
  // accountFeature: acceso, perfil y baja.
  login: '/entrar',
  register: '/registro',
  profile: '/perfil',
  // activityFeature: historial e incidencias.
  history: '/historial',
  rideDetail: '/historial/viajes/:id',
  incidents: '/incidencias',
  newIncident: '/incidencias/nueva',
  incidentDetail: '/incidencias/:id',
} as const;

/** Enlaces para `href`, `goTo` y `replaceWith`. */
export const links = {
  home: () => `#${PATHS.home}`,
  vehicles: () => `#${PATHS.vehicles}`,
  reservation: () => `#${PATHS.reservation}`,
  ride: () => `#${PATHS.ride}`,
  login: () => `#${PATHS.login}`,
  register: () => `#${PATHS.register}`,
  profile: () => `#${PATHS.profile}`,
  history: () => `#${PATHS.history}`,
  rideDetail: (rideId: string) => `#${PATHS.rideDetail.replace(':id', () => encodeURIComponent(rideId))}`,
  incidents: () => `#${PATHS.incidents}`,
  newIncident: (vehicleId?: string) =>
    `#${PATHS.newIncident}${vehicleId === undefined ? '' : `?vehiculo=${encodeURIComponent(vehicleId)}`}`,
  incidentDetail: (incidentId: string) => `#${PATHS.incidentDetail.replace(':id', () => encodeURIComponent(incidentId))}`,
} satisfies Record<keyof typeof PATHS, (id: string) => Link>;

export interface Navigation {
  goTo(link: string): void;
  /** Sin dejar la pantalla actual en el historial del navegador. */
  replaceWith(link: string): void;
}

export interface ScreenContext {
  /** Parámetros de la dirección ya decodificados, p. ej. `params.id`. */
  params: Readonly<Record<string, string>>;
  query: URLSearchParams;
  /** Se aborta al salir de la pantalla o cerrar la sesión: hay que pasarla a toda petición y espera. */
  signal: AbortSignal;
  /** Navegar da por terminada esta pantalla al momento; después, o si ya no está, no tiene efecto. */
  navigation: Navigation;
}

export interface SignedInContext extends ScreenContext {
  session: Session;
}

interface RouteDetails {
  /** Una de PATHS. */
  path: string;
  /** Encabezado h1 de la pantalla y título de la página: lo pinta el router, la pantalla no lo repite. */
  title: string;
}

/** `render` devuelve enseguida su elemento y carga los datos después, pintando solo dentro de él. */
export type Route = RouteDetails &
  (
    | { access: 'public'; render(context: ScreenContext): HTMLElement }
    | { access: 'signed-in'; render(context: SignedInContext): HTMLElement }
  );

export interface Address {
  path: string;
  query: URLSearchParams;
}

export interface RouteMatch {
  route: Route;
  params: Record<string, string>;
}

/** Lee lo que hay tras la `#`: tolera que falte la barra inicial y que sobre la final. */
export function parseHash(hash: string): Address {
  const [rawPath, ...rest] = hash.replace(/^#/, '').split('?');
  return { path: `/${segmentsOf(rawPath).join('/')}`, query: new URLSearchParams(rest.join('?')) };
}

/** La ruta que encaja con más tramos literales: `nueva` gana a `:id` sin importar el orden de registro. */
export function matchRoute(routes: readonly Route[], path: string): RouteMatch | null {
  const matches = routes.flatMap((route) => {
    const params = paramsOf(route.path, path);
    return params ? [{ route, params }] : [];
  });
  return matches.sort((a, b) => Object.keys(a.params).length - Object.keys(b.params).length)[0] ?? null;
}

function paramsOf(pattern: string, path: string): Record<string, string> | null {
  const expected = segmentsOf(pattern);
  const actual = segmentsOf(path);
  if (expected.length !== actual.length) {
    return null;
  }
  const params: Record<string, string> = {};
  for (const [index, segment] of expected.entries()) {
    if (segment.startsWith(':')) {
      const value = decode(actual[index]);
      if (value === '.' || value === '..') {
        // Como id en la ruta de una petición, el navegador lo interpretaría como «esta carpeta» o «la de arriba».
        return null;
      }
      params[segment.slice(1)] = value;
    } else if (segment !== actual[index]) {
      return null;
    }
  }
  return params;
}

function segmentsOf(path: string): string[] {
  return path.split('/').filter((segment) => segment !== '');
}

/** Un `%` mal formado se deja como está en vez de lanzar un error. */
function decode(segment: string): string {
  try {
    return decodeURIComponent(segment);
  } catch {
    return segment;
  }
}
