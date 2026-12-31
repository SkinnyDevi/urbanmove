/** Arranque: une el núcleo, el marco y las pantallas de cada feature, y reacciona a que la sesión se abra o se cierre. */
import type { SessionEnd } from '../application/sessionManager';
import { explain } from '../interfaces/ui/notifier';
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
  'page-restored': 'Por seguridad, vuelve a entrar para seguir donde estabas.',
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
  core.notifier.onFocusLost = () => shell.focusHeading();
  core.activeTrip.subscribe((trip) => shell.showTrip(trip));
  followSession(core, shell);
  core.session.restore();
  router.start();
}

/** Cualquier cambio empieza por olvidar lo de antes: también se puede abrir una sesión sobre otra sin cerrarla. */
function followSession(core: AppCore, shell: Shell): void {
  let ending = new AbortController();
  core.session.subscribe((change) => {
    ending.abort();
    ending = new AbortController();
    core.actions.forgetAll();
    core.zones.forget();
    core.activeTrip.record({ kind: 'none' });
    core.notifier.clear();
    shell.showSignedIn(change.kind === 'opened');
    if (change.kind === 'opened') {
      showTripInNavigation(core, change.session.userId, ending.signal);
    } else {
      core.notifier.ok(FAREWELL[change.reason]);
    }
  });
}

/** Solo decide si la navegación enseña «Mi viaje» o «Mi reserva»: si un servicio falla, la app sigue igual y no se avisa. */
function showTripInNavigation(core: AppCore, userId: string, signal: AbortSignal): void {
  core.activeTrip.current(userId, { signal }).catch((error: unknown) => void explain(error));
}
