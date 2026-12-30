/** Detalle de una incidencia para quien la envió: ni el técnico ni el envío a mantenimiento son asunto suyo. */
import type { IncidentReader } from '../../../application/ports/activityPorts';
import type { ZoneDirectory } from '../../../application/zoneDirectory';
import type { Incident } from '../../../domain/incident';
import { h } from '../dom';
import { VEHICLE_TYPE, when } from '../labels';
import { details, zoneLabel } from '../pieces';
import { links, type SignedInContext } from '../routes';
import { INCIDENT_STATUS, INCIDENT_TYPE } from './labels';
import { recordDetail } from './recordDetail';

const INCIDENT_ID = /^inc-[a-z0-9-]+$/;

export interface IncidentDetailDependencies {
  incidents: Pick<IncidentReader, 'byId'>;
  zones: Pick<ZoneDirectory, 'all'>;
}

export function incidentDetailView({ incidents, zones }: IncidentDetailDependencies, { params, signal }: SignedInContext): HTMLElement {
  const zone = (zoneId: string) => zoneLabel(zones, zoneId, signal);
  return recordDetail({
    id: params.id,
    format: INCIDENT_ID,
    read: (id, options) => incidents.byId(id, options),
    render: (incident) => incidentCard(incident, zone),
    texts: {
      unknown: 'No existe ninguna incidencia en esta dirección.',
      foreign: 'Esta incidencia no es tuya, así que no puedes verla.',
    },
    back: { link: links.incidents(), label: 'Ir a mis incidencias' },
    signal,
  });
}

function incidentCard(incident: Incident, zone: (zoneId: string) => HTMLElement): HTMLElement {
  const { location } = incident;
  return h(
    'article',
    { class: 'card' },
    h('header', {}, h('h2', {}, INCIDENT_TYPE[incident.type]), h('span', { class: 'badge' }, INCIDENT_STATUS[incident.status])),
    details([
      ['Vehículo', `${VEHICLE_TYPE[incident.vehicleType]} ${incident.vehicleId}`],
      ['Zona', zone(incident.zoneId)],
      ['Ubicación', location && `${location.lat}, ${location.lon}`],
      ['Enviada', when(incident.reportedAt)],
      ['En curso desde', incident.startedAt && when(incident.startedAt)],
      ['Cerrada', incident.closedAt && when(incident.closedAt)],
      ['Descripción', written(incident.description)],
      ['Resolución', incident.resolution && written(incident.resolution)],
      ['Motivo del rechazo', incident.rejectionReason && written(incident.rejectionReason)],
    ]),
  );
}

/** Texto libre: conserva los saltos de línea con que se escribió. */
function written(text: string): HTMLElement {
  return h('span', { class: 'activity-written' }, text);
}
