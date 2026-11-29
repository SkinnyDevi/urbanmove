/** Punto de entrada y composición: conecta adaptadores HTTP, casos de uso y vistas (inyección por constructor). */
import './styles.css';
import { FleetWorkflow } from './application/fleetWorkflow';
import { IdempotentActions } from './application/idempotentActions';
import { MaintenanceWorkflow } from './application/maintenanceWorkflow';
import { RelocationWorkflow } from './application/relocationWorkflow';
import { isExpired, sessionFromToken, type Session } from './domain/session';
import {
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
import { shell } from './interfaces/ui/shell';

const root = document.getElementById('app')!;
const store = new SessionStore();
const newId = () => uuidV4();
const MAX_TIMER_MS = 2_147_483_647;

function showLogin(message?: string): void {
  store.clear();
  root.replaceChildren(loginView(start, message));
}

function start(session: Session): void {
  store.save(session.token);
  const http = new HttpClient((url, init) => fetch(url, init), () => session.token, newId);
  const notifier = new Notifier(() => showLogin('La sesión ha caducado o no es válida. Vuelve a entrar.'));
  const actions = new IdempotentActions(newId);
  const fleet = new FleetWorkflow(new HttpZoneCatalog(http), new HttpFleetTelemetry(http));
  const maintenance = new MaintenanceWorkflow(new HttpMaintenanceOrders(http), actions, session.technicianId);
  const relocation = new RelocationWorkflow(new HttpRelocationOrders(http), new HttpFleetAvailability(http), actions, session.technicianId);
  root.replaceChildren(
    shell(
      session,
      [
        { id: 'maintenance', label: 'Mantenimiento', view: new MaintenanceView(maintenance, fleet, notifier, session.technicianId) },
        { id: 'relocation', label: 'Recolocación', view: new RelocationView(relocation, fleet, notifier) },
        { id: 'fleet', label: 'Flota', view: new FleetView(fleet, maintenance, notifier) },
      ],
      notifier,
      () => showLogin(),
    ),
  );
  const remaining = session.expiresAt ? session.expiresAt.getTime() - Date.now() : Infinity;
  if (!isExpired(session, new Date()) && remaining < MAX_TIMER_MS) {
    setTimeout(() => showLogin('La sesión ha caducado. Vuelve a entrar.'), remaining);
  }
}

const saved = store.load();
if (saved) {
  try {
    start(sessionFromToken(saved, new Date()));
  } catch {
    showLogin();
  }
} else {
  showLogin();
}
