/** Feature de acceso, perfil y baja de la cuenta: aquí se conectan sus adaptadores, flujos y pantallas. */
import { AccessWorkflow } from '../application/accessWorkflow';
import { HttpAccounts } from '../infrastructure/accountApis';
import { loginView, registerView } from '../interfaces/ui/account/accessViews';
import { PATHS } from '../interfaces/ui/routes';
import type { FeatureFactory } from './core';

export const accountFeature: FeatureFactory = ({ http, session, actions, notifier }) => {
  const accounts = new HttpAccounts(http);
  const access = { access: new AccessWorkflow({ accounts, actions, session }), notifier };
  return {
    routes: [
      { path: PATHS.login, title: 'Entrar', access: 'public', render: (context) => loginView(access, context) },
      { path: PATHS.register, title: 'Crear cuenta', access: 'public', render: (context) => registerView(access, context) },
    ],
  };
};
