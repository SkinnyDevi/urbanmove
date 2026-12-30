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
import { countdownNotices } from './countdown';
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
  private closed = new AbortController();
  private following = new AbortController();
  private reservation: ActiveReservation;

  constructor(private readonly options: PanelOptions) {
    this.element = h('div', {}, this.status, this.retry, this.content);
    this.reservation = options.reservation;
    this.open();
  }

  private open(): void {
    this.closed = abortableWithin(this.options.context.signal);
    this.paint();
    void this.follow(false);
    this.checkOnReturn();
  }

  private paint(): void {
    const { reservation } = this;
    const { zoneId, expiresAt } = reservation;
    const { clock, scheduler, zones } = this.options.screens;
    const secondsLeft = () => remaining(expiresAt, clock.now());
    const noticeAt = countdownNotices(secondsLeft());
    replaceChildren(
      this.content,
      h('h2', {}, vehicleName(reservation)),
      ticker({
        label: 'Tiempo restante',
        seconds: secondsLeft,
        onTick: (seconds) => this.say(noticeAt(seconds)),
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

  /** Con null no se toca: reescribir lo mismo cada segundo haría que se volviera a anunciar. */
  private say(text: string | null): void {
    if (text !== null) {
      this.status.textContent = text;
    }
  }

  private async start(): Promise<void> {
    const { screens, context } = this.options;
    const { notifier, rides } = screens;
    const { vehicleId, reservationId } = this.reservation;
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
    const { screens, context } = this.options;
    const reason = this.reason.control.value.trim() || undefined;
    if (!allValid([[this.reason, reason === undefined ? null : cancellationReasonProblem(reason)]])) {
      return;
    }
    await submit({ form: this.content, fields: { reason: this.reason }, notifier: screens.notifier }, async () => {
      const closure = await screens.reservations.cancel(this.reservation, reason, { signal: context.signal });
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
    const { screens } = this.options;
    this.following.abort();
    this.following = abortableWithin(this.closed.signal);
    const { signal } = this.following;
    this.retry.hidden = true;
    try {
      this.close(await screens.reservations.whenClosed(this.reservation, { signal, checkNow }));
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
      this.replaceBy(closure.trip.reservation);
    }
  }

  /**
   * Otra reserva hecha en otro sitio. La dirección es esta misma, así que navegar no cambiaría nada, y hay que decirlo: quien
   * iba a cancelar la anterior podría cancelar esta sin darse cuenta.
   */
  private replaceBy(other: ActiveReservation): void {
    this.reservation = other;
    this.reason.control.value = '';
    this.reason.showError(null);
    this.open();
    this.status.textContent = 'La reserva anterior ya no estaba activa. Esta es otra que tienes en marcha.';
    this.content.focus();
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
