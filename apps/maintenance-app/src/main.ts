/** Punto de entrada y composición: conecta adaptadores HTTP, casos de uso y vistas (inyección por constructor). */
import './styles.css';
import { FleetWorkflow } from './application/fleetWorkflow';
import { IdempotentActions } from './application/idempotentActions';
import { LoginWorkflow } from './application/loginWorkflow';
import { MaintenanceWorkflow } from './application/maintenanceWorkflow';
import type { Timer } from './application/ports';
import { RelocationWorkflow } from './application/relocationWorkflow';
import { SessionLifecycle } from './application/sessionLifecycle';
import type { Session } from './domain/session';
import {
  HttpAuthenticator,
  HttpFleetAvailability,
  HttpFleetTelemetry,
  HttpMaintenanceOrders,
  HttpRelocationOrders,
  HttpZoneCatalog,
} from './infrastructure/httpApis';
import { HttpClient } from './infrastructure/httpClient';
import { uuidV4 } from './infrastructure/ids';
import { SessionStore } from './infrastructure/sessionStore';
import { FleetView } from './interfaces/ui/fleetView';
import { loginView } from './interfaces/ui/loginView';
import { MaintenanceView } from './interfaces/ui/maintenanceView';
import { Notifier } from './interfaces/ui/notifier';
import { RelocationView } from './interfaces/ui/relocationView';
import { shell, type Tab } from './interfaces/ui/shell';

const root = document.getElementById('app')!;
const newId = () => uuidV4();
const now = () => new Date();
const timer: Timer = {
  schedule(task, ms) {
    const id = setTimeout(task, ms);
    return () => clearTimeout(id);
  },
};
const login = new LoginWorkflow(new HttpAuthenticator(httpClient(() => null)), now);
const lifecycle = new SessionLifecycle({
  store: new SessionStore(),
  timer,
  now,
  screens: { showApp, showLogin },
});

function httpClient(token: () => string | null): HttpClient {
  return new HttpClient((url, init) => fetch(url, init), token, newId);
}

function showLogin(message?: string): void {
  root.replaceChildren(loginView(login, (session) => lifecycle.open(session), message));
}

function showApp(session: Session): void {
  const notifier = new Notifier(() => lifecycle.expire(session));
  root.replaceChildren(shell(session, tabsFor(session, notifier), notifier, () => lifecycle.close()));
}

function tabsFor(session: Session, notifier: Notifier): Tab[] {
  const http = httpClient(() => session.token);
  const actions = new IdempotentActions(newId);
  const fleet = new FleetWorkflow(new HttpZoneCatalog(http), new HttpFleetTelemetry(http));
  const maintenance = new MaintenanceWorkflow(new HttpMaintenanceOrders(http), actions, session.technicianId);
  const relocation = new RelocationWorkflow(new HttpRelocationOrders(http), new HttpFleetAvailability(http), actions, session.technicianId);
  return [
    { id: 'maintenance', label: 'Mantenimiento', view: new MaintenanceView(maintenance, fleet, notifier, session.technicianId) },
    { id: 'relocation', label: 'Recolocación', view: new RelocationView(relocation, fleet, notifier) },
    { id: 'fleet', label: 'Flota', view: new FleetView(fleet, maintenance, notifier) },
  ];
}

lifecycle.restore();
