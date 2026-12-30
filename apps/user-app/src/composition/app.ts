/** Arranque: une el núcleo, el marco y las pantallas de cada feature, y reacciona a que la sesión se abra o se cierre. */
import type { SessionEnd } from '../application/sessionManager';
import { Router, type AddressBar } from '../interfaces/ui/router';
import { Shell } from '../interfaces/ui/shell';
import type { AppCore, FeatureFactory } from './core';

export interface AppParts {
  root: HTMLElement;
  core: AppCore;
  address: AddressBar;
  features: readonly FeatureFactory[];
}

const FAREWELL: Record<SessionEnd, string> = {
  logout: 'Has salido de tu cuenta.',
  expired: 'La sesión ha caducado. Vuelve a entrar.',
  rejected: 'La sesión ha caducado o no es válida. Vuelve a entrar.',
  'account-closed': 'Tu cuenta se ha dado de baja.',
};

export function startApp({ root, core, address, features }: AppParts): void {
  const shell = new Shell(core.notifier.element, () => core.session.close('logout'));
  const installed = features.map((feature) => feature(core));
  const router = new Router({
    routes: installed.flatMap((feature) => feature.routes),
    guards: installed.flatMap((feature) => feature.guard ?? []),
    address,
    session: core.session,
    outlet: shell.outlet,
    onShown: (path) => shell.markCurrent(path),
  });
  root.replaceChildren(shell.element);
  core.activeTrip.subscribe((trip) => shell.showTrip(trip));
  followSession(core, shell);
  core.session.restore();
  router.start();
}

function followSession(core: AppCore, shell: Shell): void {
  let ending = new AbortController();
  core.session.subscribe((change) => {
    shell.showSignedIn(change.kind === 'opened');
    if (change.kind === 'opened') {
      ending = new AbortController();
      showTripInNavigation(core, change.session.userId, ending.signal);
      return;
    }
    ending.abort();
    core.actions.forgetAll();
    core.activeTrip.record({ kind: 'none' });
    core.notifier.ok(FAREWELL[change.reason]);
  });
}

/** Solo decide si la navegación enseña «Mi viaje» o «Mi reserva»: si falla, la app sigue igual y no se avisa. */
function showTripInNavigation(core: AppCore, userId: string, signal: AbortSignal): void {
  core.activeTrip.current(userId, { signal }).catch(() => undefined);
}
