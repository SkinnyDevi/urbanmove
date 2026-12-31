/** Incidencias propias, filtradas por estado y tipo. */
import type { IncidentReader } from '../../../application/ports/activityPorts';
import { abortableWithin } from '../../../application/waiting';
import type { ZoneDirectory } from '../../../application/zoneDirectory';
import { INCIDENT_TYPES, type Incident, type IncidentStatus } from '../../../domain/incident';
import { h, select } from '../dom';
import { field, type Field } from '../forms';
import { when } from '../labels';
import { pagedList } from '../loading';
import { details, zoneLabel } from '../pieces';
import { links, type SignedInContext } from '../routes';
import { INCIDENT_STATUS, INCIDENT_TYPE } from './labels';

const STATUSES = Object.keys(INCIDENT_STATUS) as IncidentStatus[];

export interface IncidentListDependencies {
  incidents: Pick<IncidentReader, 'list'>;
  zones: Pick<ZoneDirectory, 'all'>;
}

export function incidentListView({ incidents, zones }: IncidentListDependencies, { session, signal }: SignedInContext): HTMLElement {
  const zone = (zoneId: string) => zoneLabel(zones, zoneId, signal);
  const results = h('div', { class: 'activity-results' });
  /** Señal de la lista que se ve: se aborta al sustituirla por otra y al dejar la pantalla. */
  let shown = new AbortController();
  const search = (isNewSearch: boolean) => {
    shown.abort();
    shown = abortableWithin(signal);
    const statuses = STATUSES.filter((known) => known === statusFilter.control.value);
    const type = INCIDENT_TYPES.find((known) => known === typeFilter.control.value);
    results.replaceChildren(
      pagedList({
        page: (cursor, options) => incidents.list({ userId: session.userId, statuses, type, cursor }, options),
        item: (incident) => incidentItem(incident, zone),
        label: 'incidencias',
        empty: statuses.length > 0 || type ? 'No tienes incidencias con ese filtro.' : 'No has informado de ninguna incidencia.',
        isNewSearch,
        signal: shown.signal,
      }),
    );
  };
  const statusFilter = filter({ id: 'incidents-status', label: 'Estado', texts: INCIDENT_STATUS, onChange: () => search(true) });
  const typeFilter = filter({ id: 'incidents-type', label: 'Tipo', texts: INCIDENT_TYPE, onChange: () => search(true) });
  search(false);
  return h(
    'div',
    {},
    h('p', {}, h('a', { class: 'activity-link', href: links.newIncident() }, 'Informar de una incidencia')),
    h('div', { class: 'toolbar', role: 'group', 'aria-label': 'Filtros' }, statusFilter.element, typeFilter.element),
    h('p', { class: 'hint' }, 'Una incidencia recién enviada puede tardar unos segundos en aparecer aquí.'),
    results,
  );
}

interface FilterOptions {
  id: string;
  label: string;
  /** Texto de cada valor que se puede elegir. */
  texts: Readonly<Record<string, string>>;
  onChange(): void;
}

function filter({ id, label, texts, onChange }: FilterOptions): Field {
  const options = Object.entries(texts).map(([value, text]) => ({ value, label: text }));
  return field({ id, label, control: select([{ value: '', label: 'Cualquiera' }, ...options], '', { onchange: onChange }) });
}

function incidentItem(incident: Incident, zone: (zoneId: string) => HTMLElement): HTMLLIElement {
  return h(
    'li',
    { class: 'card' },
    h(
      'header',
      {},
      h(
        'h2',
        {},
        h(
          'a',
          { class: 'activity-open', href: links.incidentDetail(incident.incidentId) },
          `${INCIDENT_TYPE[incident.type]} · ${when(incident.reportedAt)}`,
        ),
      ),
      h('span', { class: 'badge' }, INCIDENT_STATUS[incident.status]),
    ),
    details([['Vehículo', incident.vehicleId], ['Zona', zone(incident.zoneId)]]),
  );
}
