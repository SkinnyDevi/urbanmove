/** Detalle de un viaje. Se lee por su id, que es consistente: se abre justo al terminarlo y el listado puede ir con retraso. */
import type { RideReader } from '../../../application/ports/tripPorts';
import type { ZoneDirectory } from '../../../application/zoneDirectory';
import { isActiveRide, type Ride } from '../../../domain/ride';
import { h } from '../dom';
import { duration, money, VEHICLE_TYPE, when } from '../labels';
import { details, zoneLabel } from '../pieces';
import { links, type SignedInContext } from '../routes';
import { RIDE_STATUS } from './labels';
import { recordDetail } from './recordDetail';

/** Como en rides.yaml: 64 caracteres como máximo, contando el prefijo. */
const RIDE_ID = /^ride-[a-z0-9-]{1,59}$/;

export interface RideDetailDependencies {
  rides: Pick<RideReader, 'byId'>;
  zones: Pick<ZoneDirectory, 'all'>;
}

export function rideDetailView({ rides, zones }: RideDetailDependencies, { params, signal }: SignedInContext): HTMLElement {
  const zone = (zoneId: string) => zoneLabel(zones, zoneId, signal);
  return recordDetail({
    id: params.id,
    format: RIDE_ID,
    read: (id, options) => rides.byId(id, options),
    render: (ride) => rideCard(ride, zone),
    texts: { unknown: 'No existe ningún viaje en esta dirección.', foreign: 'Este viaje no es tuyo, así que no puedes verlo.' },
    back: { link: links.history(), label: 'Ir al historial' },
    signal,
  });
}

function rideCard(ride: Ride, zone: (zoneId: string) => HTMLElement): HTMLElement {
  return h(
    'article',
    { class: 'card' },
    h(
      'header',
      {},
      h('h2', {}, `${VEHICLE_TYPE[ride.vehicleType]} ${ride.vehicleId}`),
      h('span', { class: 'badge' }, RIDE_STATUS[ride.status]),
    ),
    isActiveRide(ride) && h('p', {}, 'Este viaje sigue en curso: el coste se sabrá al terminarlo.'),
    details([['Origen', zone(ride.originZoneId)], ['Salida', when(ride.startedAt)], ...ending(ride, zone)]),
    h(
      'p',
      { class: 'actions' },
      isActiveRide(ride) && h('a', { class: 'activity-link', href: links.ride() }, 'Ir a mi viaje'),
      h('a', { class: 'activity-link', href: links.newIncident(ride.vehicleId) }, 'Informar de un problema con este vehículo'),
    ),
  );
}

function ending(ride: Ride, zone: (zoneId: string) => HTMLElement): Parameters<typeof details>[0] {
  if (isActiveRide(ride)) {
    return [];
  }
  return [
    ['Destino', zone(ride.destinationZoneId)],
    ['Llegada', when(ride.finishedAt)],
    ['Duración', duration(ride.durationSeconds)],
    ['Distancia', ride.distanceKm !== null && `${ride.distanceKm.toLocaleString('es-ES')} km`],
    ['Coste', money(ride.preliminaryCost)],
  ];
}
