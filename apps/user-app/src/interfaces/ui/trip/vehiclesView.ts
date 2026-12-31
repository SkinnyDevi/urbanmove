/** Pantalla de vehículos: los que están libres, por zona y tipo, y lo que se puede hacer con cada uno. */
import { vehicleOf, type CurrentTrip } from '../../../application/activeTrip';
import type { ClaimOptions, ClaimResult } from '../../../application/vehicleClaims';
import { abortableWithin } from '../../../application/waiting';
import { VEHICLE_TYPES, type VehicleAvailability } from '../../../domain/fleet';
import { h, replaceChildren, select } from '../dom';
import { field, whileBusy } from '../forms';
import { VEHICLE_TYPE, vehicleName } from '../labels';
import { pagedList } from '../loading';
import { explain } from '../notifier';
import { details, zoneLabel } from '../pieces';
import { links, type SignedInContext } from '../routes';
import { followClaim, tripLink, type TripScreens } from './tripPieces';

type VehicleScreens = Pick<TripScreens, 'fleet' | 'reservations' | 'rides' | 'trips' | 'zones' | 'notifier'>;

export function vehiclesScreen(screens: VehicleScreens, context: SignedInContext): HTMLElement {
  return new VehiclesView(screens, context).element;
}

interface VehicleAction {
  vehicleId: string;
  /** Lo que se dice mientras dura. */
  progress: string;
  send(options: ClaimOptions): Promise<ClaimResult>;
}

interface ActionButton {
  label: string;
  style: string;
  act(): Promise<void>;
}

const REPORT = 'Informar de una incidencia';
const DOUBT = 'El servicio está tardando en responder. Estamos comprobando si se ha hecho: no hace falta que lo repitas.';
const REMOVED = 'Ese vehículo ya es el de tu trayecto: lo hemos quitado de la lista.';
const BANNER: Record<CurrentTrip['kind'], readonly [string, string] | null> = {
  riding: ['Tienes un viaje en curso.', 'Ir a mi viaje'],
  reserved: ['Tienes una reserva activa.', 'Ir a mi reserva'],
  none: null,
};

class VehiclesView {
  readonly element: HTMLElement;
  /** Lo que se bloquea durante una acción. El aviso de progreso va fuera: un lector de pantalla no anuncia lo que está ocupado. */
  private readonly content: HTMLElement;
  private readonly banner = h('div', { class: 'trip-banner' });
  private readonly status = h('p', { class: 'trip-status', role: 'status' });
  private readonly zone = field({ id: 'vehicles-zone', label: 'Zona', control: select([{ value: '', label: 'Todas' }], '') });
  private readonly type = field({
    id: 'vehicles-type',
    label: 'Tipo',
    control: select([{ value: '', label: 'Todos' }, ...VEHICLE_TYPES.map((value) => ({ value, label: VEHICLE_TYPE[value] }))], ''),
  });
  private readonly results = h('section', { 'aria-label': 'Vehículos disponibles', tabindex: -1, class: 'trip-results' });
  private readonly zonesNotice = h('p', { class: 'hint', role: 'status' });
  /** De la lista que se ve: cambiar de filtro cancela la anterior. */
  private listing: AbortController;

  constructor(
    private readonly screens: VehicleScreens,
    private readonly context: SignedInContext,
  ) {
    const filters = h('div', { class: 'toolbar', role: 'group', 'aria-label': 'Filtros' }, this.zone.element, this.type.element);
    filters.addEventListener('change', () => this.refresh());
    this.content = h('div', {}, filters, this.zonesNotice, this.results);
    this.element = h('div', {}, this.banner, this.status, this.content);
    this.listing = this.search({ isNewSearch: false });
    this.watchTrip();
  }

  private refresh(): void {
    this.listing.abort();
    this.listing = this.search({ isNewSearch: true });
  }

  private search({ isNewSearch }: { isNewSearch: boolean }): AbortController {
    const listing = abortableWithin(this.context.signal);
    const query = {
      zoneId: this.zone.control.value || undefined,
      vehicleType: VEHICLE_TYPES.find((type) => type === this.type.control.value),
    };
    const list = pagedList<VehicleAvailability>({
      signal: listing.signal,
      label: 'vehículos',
      isNewSearch,
      empty: 'Ahora mismo no hay vehículos libres con estos filtros. Prueba con otra zona u otro tipo.',
      page: (cursor, options) => this.screens.fleet.search({ ...query, cursor }, options),
      item: (vehicle) => this.card(vehicle),
    });
    replaceChildren(this.results, list);
    void this.offerZones(listing.signal);
    return listing;
  }

  /** Con cada lista, por si el catálogo falló la vez anterior; si ya se tiene, no cuesta ninguna petición. */
  private async offerZones(signal: AbortSignal): Promise<void> {
    const { control } = this.zone;
    try {
      const zones = await this.screens.zones.all({ signal });
      if (control.childElementCount === 1) {
        control.append(...zones.map(({ zoneId, name }) => h('option', { value: zoneId }, name)));
      }
      this.zonesNotice.textContent = '';
    } catch (error) {
      if (explain(error)) {
        this.zonesNotice.textContent = 'No se han podido cargar los nombres de las zonas.';
      }
    }
  }

  private card(vehicle: VehicleAvailability): HTMLLIElement {
    const { vehicleId } = vehicle;
    const name = vehicleName(vehicle);
    const { signal, session } = this.context;
    const { userId } = session;
    const { reservations, rides, zones } = this.screens;
    const reserve: ActionButton = {
      label: 'Reservar',
      style: 'primary',
      act: () => this.act({ vehicleId, progress: 'Reservando…', send: (options) => reservations.reserve(userId, vehicleId, options) }),
    };
    const start: ActionButton = {
      label: 'Empezar viaje',
      style: 'secondary',
      act: () => this.act({ vehicleId, progress: 'Empezando el viaje…', send: (options) => rides.start(userId, { vehicleId }, options) }),
    };
    return h(
      'li',
      { class: 'card', 'data-vehicle': vehicleId },
      h('header', {}, h('h2', {}, name), vehicle.batteryLow && h('span', { class: 'badge badge-warn' }, 'Batería baja')),
      details([['Zona', zoneLabel(zones, vehicle.zoneId, signal)]]),
      h('div', { class: 'actions' }, actionButton(reserve, name), actionButton(start, name)),
      h('a', { class: 'trip-report', href: links.newIncident(vehicleId), 'aria-label': `${REPORT}: ${name}` }, REPORT),
    );
  }

  /** Bloquea todos los vehículos y los filtros: mientras no se sabe el resultado, no se puede pedir otro vehículo. */
  private act({ vehicleId, progress, send }: VehicleAction): Promise<void> {
    const { notifier } = this.screens;
    const { signal, navigation } = this.context;
    return whileBusy(this.content, () =>
      notifier.guard(async () => {
        notifier.clear();
        this.status.textContent = progress;
        try {
          const result = await send({ signal, onDoubt: () => (this.status.textContent = DOUBT) });
          const refusal = followClaim(result, { vehicleId, notifier, go: (link) => navigation.goTo(link) });
          if (refusal?.problem.kind === 'vehicle-not-available') {
            this.refresh();
            this.results.focus();
          }
        } finally {
          this.status.textContent = '';
        }
      }),
    );
  }

  /** La lista ha podido llegar antes de saber que el vehículo es el del trayecto en marcha: ya no se puede pedir. */
  private removeCard(vehicleId: string | null): void {
    const cards = [...this.results.querySelectorAll<HTMLElement>('[data-vehicle]')];
    const card = cards.find(({ dataset }) => dataset.vehicle === vehicleId);
    if (!card) {
      return;
    }
    const hadFocus = card.contains(document.activeElement);
    card.remove();
    if (hadFocus) {
      this.results.focus();
      // El recordatorio de arriba no se anuncia, y quien estaba en la tarjeta tiene que saber por qué se ha movido el foco.
      this.status.textContent = REMOVED;
    }
    if (cards.length === 1) {
      this.refresh();
    }
  }

  /** Lo que se empezó en otro dispositivo, o se pidió justo antes de salir de una pantalla, puede no saberse todavía. */
  private watchTrip(): void {
    const { trips } = this.screens;
    const { signal, session } = this.context;
    let shown: CurrentTrip['kind'] | null = null;
    const paint = (trip: CurrentTrip) => {
      this.removeCard(vehicleOf(trip));
      if (trip.kind === shown) {
        return;
      }
      shown = trip.kind;
      const texts = BANNER[trip.kind];
      replaceChildren(this.banner, texts && h('p', { class: 'card' }, `${texts[0]} `, h('a', { href: tripLink(trip) }, texts[1])));
    };
    paint(trips.known());
    signal.addEventListener('abort', trips.subscribe(paint), { once: true });
    trips.current(session.userId, { signal }).catch((error: unknown) => void explain(error));
  }
}

/** Los botones se repiten en cada tarjeta: su nombre accesible dice de qué vehículo son. */
function actionButton({ label, style, act }: ActionButton, vehicle: string): HTMLButtonElement {
  return h('button', { type: 'button', class: style, 'aria-label': `${label}: ${vehicle}`, onclick: () => void act() }, label);
}
