/** Feature de historial e incidencias: aquí se conectan sus adaptadores, flujos y pantallas. */
import { IncidentWorkflow } from '../application/incidentWorkflow';
import { HttpActivity, HttpIncidents } from '../infrastructure/activityApis';
import { HttpRides } from '../infrastructure/tripApis';
import '../interfaces/ui/activity/activity.css';
import { historyView } from '../interfaces/ui/activity/historyView';
import { incidentDetailView } from '../interfaces/ui/activity/incidentDetailView';
import { incidentListView } from '../interfaces/ui/activity/incidentListView';
import { NewIncidentView } from '../interfaces/ui/activity/newIncidentView';
import { rideDetailView } from '../interfaces/ui/activity/rideDetailView';
import { PATHS, type Route, type SignedInContext } from '../interfaces/ui/routes';
import type { FeatureFactory } from './core';

export const activityFeature: FeatureFactory = ({ http, actions, zones, locator, notifier }) => {
  const rides = new HttpRides(http);
  const activity = new HttpActivity(http);
  const incidents = new HttpIncidents(http);
  const workflow = new IncidentWorkflow(incidents, actions);
  return {
    routes: [
      screen(PATHS.history, 'Historial', (context) => historyView({ rides, activity, zones }, context)),
      screen(PATHS.rideDetail, 'Detalle del viaje', (context) => rideDetailView({ rides, zones }, context)),
      screen(PATHS.incidents, 'Incidencias', (context) => incidentListView({ incidents, zones }, context)),
      screen(PATHS.newIncident, 'Nueva incidencia', (context) => new NewIncidentView({ workflow, locator, notifier }, context).element),
      screen(PATHS.incidentDetail, 'Detalle de la incidencia', (context) => incidentDetailView({ incidents, zones }, context)),
    ],
  };
};

function screen(path: string, title: string, render: (context: SignedInContext) => HTMLElement): Route {
  return { path, title, access: 'signed-in', render };
}
