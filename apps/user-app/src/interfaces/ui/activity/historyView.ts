/** Historial: los viajes (rides) y la actividad (history), cada uno con su carga para que el fallo de uno no tape el otro. */
import type { ActivityReader } from '../../../application/ports/activityPorts';
import type { RideReader } from '../../../application/ports/tripPorts';
import type { ZoneDirectory } from '../../../application/zoneDirectory';
import type { Ride } from '../../../domain/ride';
import { h } from '../dom';
import { duration, money, VEHICLE_TYPE, when } from '../labels';
import { pagedList } from '../loading';
import { details, zoneLabel } from '../pieces';
import { links, type SignedInContext } from '../routes';
import { activityItem } from './activityItem';
import { RIDE_STATUS } from './labels';

export interface HistoryDependencies {
  rides: Pick<RideReader, 'list'>;
  activity: ActivityReader;
  zones: Pick<ZoneDirectory, 'all'>;
}

export function historyView({ rides, activity, zones }: HistoryDependencies, { session, signal }: SignedInContext): HTMLElement {
  const { userId } = session;
  const zone = (zoneId: string) => zoneLabel(zones, zoneId, signal);
  const trips = pagedList({
    page: (cursor, options) => rides.list({ userId, cursor }, options),
    item: (ride) => rideItem(ride, zone),
    label: 'viajes',
    empty: 'Todavía no has hecho ningún viaje.',
    signal,
  });
  const events = pagedList({
    page: (cursor, options) => activity.ofUser({ userId, cursor }, options),
    item: (event) => activityItem(event, zone),
    label: 'actividad',
    empty: 'Todavía no hay actividad.',
    signal,
  });
  return h(
    'div',
    { class: 'activity-sections' },
    // Los dos servicios listan con retraso.
    h('p', { class: 'hint' }, 'Lo que acabas de hacer puede tardar unos segundos en aparecer en tus viajes y en tu actividad.'),
    section('history-rides', 'Viajes', trips),
    section('history-activity', 'Actividad', events),
  );
}

function section(id: string, title: string, list: HTMLElement): HTMLElement {
  return h('section', { 'aria-labelledby': id }, h('h2', { id }, title), list);
}

function rideItem(ride: Ride, zone: (zoneId: string) => HTMLElement): HTMLLIElement {
  const finished = ride.status === 'FINISHED' ? ride : null;
  return h(
    'li',
    { class: 'card' },
    h(
      'header',
      {},
      h(
        'h3',
        {},
        h(
          'a',
          { class: 'activity-open', href: links.rideDetail(ride.rideId) },
          `${VEHICLE_TYPE[ride.vehicleType]} · ${when(ride.startedAt)}`,
        ),
      ),
      h('span', { class: 'badge' }, RIDE_STATUS[ride.status]),
    ),
    details([
      ['Origen', zone(ride.originZoneId)],
      ['Destino', finished && zone(finished.destinationZoneId)],
      ['Duración', finished && duration(finished.durationSeconds)],
      ['Coste', finished && money(finished.preliminaryCost)],
    ]),
  );
}
