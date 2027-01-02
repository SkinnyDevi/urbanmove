/** Pantalla del viaje en marcha: cuánto lleva y cómo terminarlo. El coste lo calcula rides y se ve en el detalle. */
import type { Zone } from '../../../domain/fleet';
import { distanceProblem, elapsed, type ActiveRide } from '../../../domain/ride';
import { h, select } from '../dom';
import { allValid, createForm, field, submit, type Field } from '../forms';
import { vehicleName, when } from '../labels';
import { loadable } from '../loading';
import { deadEnd, details, zoneLabel } from '../pieces';
import { links, type SignedInContext } from '../routes';
import { ticker, type TripScreens } from './tripPieces';

type RideScreens = Pick<TripScreens, 'trips' | 'rides' | 'zones' | 'notifier' | 'clock' | 'scheduler'>;

export function rideScreen(screens: RideScreens, context: SignedInContext): HTMLElement {
  const { session, signal } = context;
  return loadable({
    signal,
    load: (options) => screens.trips.current(session.userId, options),
    render: (trip) => {
      switch (trip.kind) {
        case 'riding':
          return ridePanel(trip.ride, screens, context);
        case 'reserved':
          return deadEnd([h('p', {}, 'No tienes ningún viaje en curso, pero sí una reserva.')], {
            link: links.reservation(),
            label: 'Ir a mi reserva',
          });
        case 'none':
          return deadEnd([h('p', {}, 'No tienes ningún viaje en curso.')], { link: links.vehicles(), label: 'Buscar un vehículo' });
      }
    },
  });
}

/** El reloj no espera a las zonas; el formulario sí, porque sin ellas no se puede decir dónde queda el vehículo. */
function ridePanel(ride: ActiveRide, screens: RideScreens, context: SignedInContext): HTMLElement {
  const { clock, scheduler, zones } = screens;
  const { signal } = context;
  return h(
    'div',
    { class: 'card trip-panel' },
    h('h2', {}, vehicleName(ride)),
    ticker({ label: 'Tiempo de viaje', seconds: () => elapsed(ride.startedAt, clock.now()), scheduler, signal }),
    details([
      ['Zona de salida', zoneLabel(zones, ride.originZoneId, signal)],
      ['Empezó', when(ride.startedAt)],
    ]),
    loadable({
      signal,
      load: (options) => zones.all(options),
      render: (catalog) => finishForm({ ride, zones: catalog, screens, context }),
    }),
    h('p', { class: 'hint' }, 'Verás el coste al terminar el viaje.'),
  );
}

interface FinishOptions {
  ride: ActiveRide;
  zones: readonly Zone[];
  screens: RideScreens;
  context: SignedInContext;
}

interface FinishFields extends Record<string, Field> {
  destinationZoneId: Field;
  distanceKm: Field;
}

function finishForm({ ride, zones, screens, context }: FinishOptions): HTMLFormElement {
  const options = [{ value: '', label: 'Elige una zona' }, ...zones.map(({ zoneId, name }) => ({ value: zoneId, label: name }))];
  const fields: FinishFields = {
    destinationZoneId: field({
      id: 'ride-destination',
      label: 'Zona donde dejas el vehículo',
      control: select(options, '', { required: true }),
    }),
    distanceKm: field({
      id: 'ride-distance',
      label: 'Distancia en kilómetros (opcional)',
      control: h('input', { type: 'text', inputmode: 'decimal', autocomplete: 'off' }),
      hint: 'Aproximada, por ejemplo 6,4.',
    }),
  };
  const send = (form: HTMLFormElement) => {
    const end = readEnd(fields);
    if (!end) {
      return;
    }
    void submit({ form, fields, notifier: screens.notifier }, async () => {
      await screens.rides.finish({ rideId: ride.rideId, ...end }, { signal: context.signal });
      screens.notifier.ok('Viaje terminado.');
      context.navigation.replaceWith(links.rideDetail(ride.rideId));
    });
  };
  const button = h('button', { type: 'submit', class: 'primary' }, 'Terminar viaje');
  return createForm(send, fields.destinationZoneId.element, fields.distanceKm.element, button);
}

/** null si hay algo que corregir, ya señalado en su campo. */
function readEnd({ destinationZoneId, distanceKm }: FinishFields): { destinationZoneId: string; distanceKm?: number } | null {
  const zoneId = destinationZoneId.control.value;
  const written = distanceKm.control.value.trim();
  const distance = written === '' ? undefined : kilometres(written);
  const isValid = allValid([
    [destinationZoneId, zoneId === '' ? 'Elige la zona donde dejas el vehículo' : null],
    [distanceKm, distance === undefined ? null : distanceProblem(distance)],
  ]);
  return isValid ? { destinationZoneId: zoneId, distanceKm: distance } : null;
}

/** NaN si no son solo cifras con, como mucho, un separador decimal: `Number` admite también `0x10` o `1e200`. */
function kilometres(written: string): number {
  return /^\d+([.,]\d+)?$/.test(written) ? Number(written.replace(',', '.')) : NaN;
}
