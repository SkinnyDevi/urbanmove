/** Pantalla de la reserva: cuánto queda, empezar el viaje o cancelarla, y qué ha sido de ella cuando deja de estar activa. */
import type { Closure } from '../../../application/reservationWorkflow';
import { abortableWithin } from '../../../application/waiting';
import { cancellationReasonProblem, remaining, type ActiveReservation } from '../../../domain/reservation';
import { h, replaceChildren, type Link } from '../dom';
import { allValid, createForm, field, submit } from '../forms';
import { when } from '../labels';
import { loadable } from '../loading';
import { details, zoneLabel } from '../pieces';
import { links, type SignedInContext } from '../routes';
import { followClaim, nothingHere, ticker, vehicleName, type TripScreens } from './tripPieces';

export function reservationScreen(screens: TripScreens, context: SignedInContext): HTMLElement {
  const { session, signal, navigation } = context;
  return loadable({
    signal,
    load: (options) => screens.trips.current(session.userId, options),
    render: (trip) => {
      if (trip.kind === 'reserved') {
        return new ReservationPanel({ screens, context, reservation: trip.reservation }).element;
      }
      if (trip.kind === 'riding') {
        navigation.replaceWith(links.ride());
        return null;
      }
      return nothingHere('No tienes ninguna reserva activa.', links.vehicles(), 'Buscar un vehículo');
    },
  });
}

/** Lo que se anuncia al pasar por cada uno de estos segundos, de menos a más: la cuenta atrás en sí no se anuncia. */
const WARNINGS: ReadonlyArray<readonly [number, string]> = [
  [0, 'Se ha agotado el tiempo. Estamos comprobando la reserva…'],
  [60, 'Queda 1 minuto de reserva.'],
  [300, 'Quedan 5 minutos de reserva.'],
];
const DOUBT = 'El servicio está tardando en responder. Estamos comprobando si el viaje ha empezado…';
/** Al volver a la pestaña tras este rato, la reserva puede haber cambiado sin que la app se enterara. */
const AWAY_MS = 30_000;

interface PanelOptions {
  screens: TripScreens;
  context: SignedInContext;
  reservation: ActiveReservation;
}

class ReservationPanel {
  readonly element: HTMLElement;
  private readonly status = h('p', { class: 'trip-status', role: 'status' });
  private readonly content = h('div', { class: 'card trip-panel', tabindex: -1 });
  private readonly reason = field({
    id: 'reservation-reason',
    label: 'Motivo de la cancelación (opcional)',
    control: h('input', { type: 'text', autocomplete: 'off' }),
  });
  private readonly retry = h(
    'button',
    { type: 'button', class: 'secondary', hidden: true, onclick: () => void this.follow(true) },
    'Volver a comprobar',
  );
  /** Se aborta al salir y también cuando la reserva se cierra: el reloj y las consultas dejan de tener sentido. */
  private readonly closed: AbortController;
  private following: AbortController;
  private lastSeconds: number | null = null;

  constructor(private readonly options: PanelOptions) {
    this.closed = abortableWithin(options.context.signal);
    this.following = abortableWithin(this.closed.signal);
    this.element = h('div', {}, this.status, this.retry, this.content);
    this.paint();
    void this.follow(false);
    this.checkOnReturn();
  }

  private paint(): void {
    const { reservation, screens } = this.options;
    const { zoneId, expiresAt } = reservation;
    const { clock, scheduler, zones } = screens;
    replaceChildren(
      this.content,
      h('h2', {}, vehicleName(reservation)),
      ticker({
        label: 'Tiempo restante',
        seconds: () => remaining(expiresAt, clock.now()),
        onTick: (seconds) => this.warn(seconds),
        scheduler,
        signal: this.closed.signal,
      }),
      details([
        ['Zona', zoneLabel(zones, zoneId, this.closed.signal)],
        ['Caduca', when(expiresAt)],
      ]),
      h('button', { type: 'button', class: 'primary', onclick: () => void this.start() }, 'Empezar viaje'),
      createForm(
        () => void this.cancel(),
        this.reason.element,
        h('button', { type: 'submit', class: 'danger' }, 'Cancelar reserva'),
      ),
    );
  }

  private warn(seconds: number): void {
    const last = this.lastSeconds ?? (seconds === 0 ? Infinity : seconds);
    const crossed = WARNINGS.find(([limit]) => seconds <= limit && last > limit);
    if (crossed) {
      this.status.textContent = crossed[1];
    }
    this.lastSeconds = seconds;
  }

  private async start(): Promise<void> {
    const { screens, context, reservation } = this.options;
    const { notifier, rides } = screens;
    const { vehicleId, reservationId } = reservation;
    await submit({ form: this.content, fields: {}, notifier }, async () => {
      const result = await rides.start(context.session.userId, { vehicleId, reservationId }, {
        signal: context.signal,
        onDoubt: () => (this.status.textContent = DOUBT),
      });
      const refusal = followClaim(result, { vehicleId, notifier, go: (link) => this.leaveFor(link) });
      if (refusal && this.status.textContent === DOUBT) {
        this.status.textContent = '';
      }
      if (refusal?.problem.kind === 'invalid-state-transition') {
        void this.follow(true);
      }
    });
  }

  private async cancel(): Promise<void> {
    const { screens, context, reservation } = this.options;
    const reason = this.reason.control.value.trim() || undefined;
    if (!allValid([[this.reason, reason === undefined ? null : cancellationReasonProblem(reason)]])) {
      return;
    }
    await submit({ form: this.content, fields: { reason: this.reason }, notifier: screens.notifier }, async () => {
      const closure = await screens.reservations.cancel(reservation, reason, { signal: context.signal });
      if (closure.kind === 'cancelled' && !closure.bySystem) {
        screens.notifier.ok('Reserva cancelada.');
        this.leaveFor(links.vehicles());
      } else {
        this.close(closure);
      }
    });
  }

  /** Vigila la reserva hasta que se cierra; llamarla otra vez sustituye a la vigilancia anterior. */
  private async follow(checkNow: boolean): Promise<void> {
    const { screens, reservation } = this.options;
    this.following.abort();
    this.following = abortableWithin(this.closed.signal);
    const { signal } = this.following;
    this.retry.hidden = true;
    try {
      this.close(await screens.reservations.whenClosed(reservation, { signal, checkNow }));
    } catch (error) {
      screens.notifier.error(error);
      this.retry.hidden = signal.aborted;
    }
  }

  private checkOnReturn(): void {
    const { clock } = this.options.screens;
    let leftAt = clock.now().getTime();
    const onChange = () => {
      const now = clock.now().getTime();
      if (document.visibilityState === 'hidden') {
        leftAt = now;
      } else if (now - leftAt >= AWAY_MS) {
        void this.follow(true);
      }
    };
    document.addEventListener('visibilitychange', onChange, { signal: this.closed.signal });
  }

  private close(closure: Closure): void {
    if (this.closed.signal.aborted) {
      return;
    }
    this.closed.abort();
    this.retry.hidden = true;
    if (closure.kind === 'ride-finished') {
      this.leaveFor(links.rideDetail(closure.rideId));
    } else if (closure.kind !== 'moved') {
      this.showEnd(closureText(closure));
    } else if (closure.trip.kind === 'riding') {
      this.leaveFor(links.ride());
    } else {
      // Otra reserva hecha en otro sitio: la dirección es esta misma, así que navegar no cambiaría nada.
      this.element.replaceWith(new ReservationPanel({ ...this.options, reservation: closure.trip.reservation }).element);
    }
  }

  private showEnd(text: string): void {
    const hadFocus = this.content.contains(document.activeElement);
    this.status.textContent = text;
    replaceChildren(this.content, h('a', { href: links.vehicles() }, 'Buscar otro vehículo'));
    if (hadFocus) {
      this.content.focus();
    }
  }

  /** Sin dejar en el historial una reserva que ya no está. */
  private leaveFor(link: Link): void {
    this.options.context.navigation.replaceWith(link);
  }
}

function closureText(closure: Extract<Closure, { kind: 'expired' | 'cancelled' }>): string {
  if (closure.kind === 'expired') {
    return 'La reserva ha caducado y el vehículo vuelve a estar libre.';
  }
  return closure.bySystem
    ? 'El sistema ha cancelado la reserva porque el vehículo ha dejado de estar disponible.'
    : 'La reserva está cancelada.';
}
