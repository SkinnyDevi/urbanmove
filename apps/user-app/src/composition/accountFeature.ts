/** Feature de acceso, perfil y baja de la cuenta: aquí se conectan sus adaptadores, flujos y pantallas. */
import { AccessWorkflow } from '../application/accessWorkflow';
import { ClosureWorkflow } from '../application/closureWorkflow';
import { ProfileFinder } from '../application/profileFinder';
import { ProfileWorkflow } from '../application/profileWorkflow';
import { HttpAccounts, HttpProfiles } from '../infrastructure/accountApis';
import { loginView, registerView } from '../interfaces/ui/account/accessViews';
import { ProfileScreen } from '../interfaces/ui/account/profileView';
import { links, PATHS } from '../interfaces/ui/routes';
import type { FeatureFactory } from './core';

/** Un viaje en curso impide terminar la baja: hay que poder acabarlo y ver lo que ha costado. */
const ALLOWED_IN_CLOSURE: readonly string[] = [PATHS.ride, PATHS.rideDetail];

export const accountFeature: FeatureFactory = ({ http, scheduler, session, actions, zones, activeTrip, closureMarks, notifier }) => {
  const accounts = new HttpAccounts(http);
  const profiles = new HttpProfiles(http);
  const access = { access: new AccessWorkflow({ accounts, actions, session }), notifier };
  const closure = new ClosureWorkflow({ activeTrip, accounts, profiles, marks: closureMarks, session, scheduler });
  const finder = new ProfileFinder({ profiles, scheduler });
  const profile = { finder, workflow: new ProfileWorkflow(profiles), closure, zones, notifier };
  return {
    routes: [
      { path: PATHS.login, title: 'Entrar', access: 'public', render: (context) => loginView(access, context) },
      { path: PATHS.register, title: 'Crear cuenta', access: 'public', render: (context) => registerView(access, context) },
      { path: PATHS.profile, title: 'Perfil', access: 'signed-in', render: (context) => new ProfileScreen(profile, context).element },
    ],
    // Una baja a medias se termina antes de seguir usando la app, también tras recargar o volver a entrar.
    guard: ({ userId }, requested) => (closure.isPending(userId) && !ALLOWED_IN_CLOSURE.includes(requested) ? links.profile() : null),
  };
};
