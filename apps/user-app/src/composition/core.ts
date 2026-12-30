/** Núcleo común que reciben las tres features y contrato que cumple cada una para aportar sus pantallas. */
import { ActiveTrip } from '../application/activeTrip';
import { IdempotentActions } from '../application/idempotentActions';
import type { Clock, ClosureMarks, DeviceLocator, NewId, PendingTripStore, Scheduler, TokenStore } from '../application/ports/devicePorts';
import { SessionManager } from '../application/sessionManager';
import { ZoneDirectory } from '../application/zoneDirectory';
import { BrowserLocator, BrowserScheduler, uuidV4 } from '../infrastructure/browserDevice';
import { StoredClosureMarks, StoredPendingTrip, StoredToken, TolerantStorage } from '../infrastructure/browserStorage';
import { HttpClient, type FetchFn } from '../infrastructure/httpClient';
import { ServerClock } from '../infrastructure/serverClock';
import { HttpReservations, HttpRides, HttpZoneCatalog } from '../infrastructure/tripApis';
import { Notifier } from '../interfaces/ui/notifier';
import type { SessionGuard } from '../interfaces/ui/router';
import type { Navigation, Route } from '../interfaces/ui/routes';

/** Lo que aporta el navegador; los tests lo sustituyen entero. */
export interface Platform {
  fetchFn: FetchFn;
  localTime: () => number;
  random: () => number;
  newId: NewId;
  scheduler: Scheduler;
  tokens: TokenStore;
  pendingTrip: PendingTripStore;
  closureMarks: ClosureMarks;
  locator: DeviceLocator;
  navigation: Navigation;
}

export interface AppCore {
  http: HttpClient;
  /** Hora del servidor. */
  clock: Clock;
  scheduler: Scheduler;
  /** `open(token)` tras el login y `close(motivo)`: el router y el marco reaccionan solos. */
  session: SessionManager;
  actions: IdempotentActions;
  zones: ZoneDirectory;
  activeTrip: ActiveTrip;
  pendingTrip: PendingTripStore;
  closureMarks: ClosureMarks;
  locator: DeviceLocator;
  notifier: Notifier;
  /** Para lo que ocurre fuera de una pantalla; dentro de ella se usa la del contexto, que caduca al salir. */
  navigation: Navigation;
}

/** Parte de la app con sus propias pantallas y, si hace falta, una condición que el router comprueba antes de cada una. */
export interface Feature {
  routes: readonly Route[];
  guard?: SessionGuard;
}

export type FeatureFactory = (core: AppCore) => Feature;

export function createCore(platform: Platform): AppCore {
  const { scheduler, newId, tokens, pendingTrip, closureMarks, locator, navigation } = platform;
  const clock = new ServerClock(platform.localTime);
  const session = new SessionManager({ tokens, clock, scheduler });
  const http = new HttpClient({ fetchFn: platform.fetchFn, session, clock, scheduler, newId, random: platform.random });
  const actions = new IdempotentActions(newId);
  return {
    http,
    clock,
    scheduler,
    session,
    actions,
    zones: new ZoneDirectory(new HttpZoneCatalog(http)),
    activeTrip: new ActiveTrip({ rides: new HttpRides(http), reservations: new HttpReservations(http), actions, scheduler }),
    pendingTrip,
    closureMarks,
    locator,
    notifier: new Notifier(scheduler),
    navigation,
  };
}

export function browserPlatform(page: Window, navigation: Navigation): Platform {
  const scheduler = new BrowserScheduler();
  return {
    fetchFn: (url, init) => page.fetch(url, init),
    localTime: () => Date.now(),
    random: Math.random,
    newId: () => uuidV4(),
    scheduler,
    tokens: new StoredToken(new TolerantStorage(() => page.sessionStorage)),
    pendingTrip: new StoredPendingTrip(new TolerantStorage(() => page.sessionStorage)),
    closureMarks: new StoredClosureMarks(new TolerantStorage(() => page.localStorage)),
    locator: new BrowserLocator(page.navigator.geolocation, scheduler),
    navigation,
  };
}
