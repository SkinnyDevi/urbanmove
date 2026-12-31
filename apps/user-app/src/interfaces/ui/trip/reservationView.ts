/** Pantalla de la reserva: cuánto queda, empezar el viaje o cancelarla, y qué ha sido de ella cuando deja de estar activa. */
import type { Closure } from '../../../application/reservationWorkflow';
import { abortableWithin } from '../../../application/waiting';
import { cancellationReasonProblem, remaining, type ActiveReservation } from '../../../domain/reservation';
import { h, type Child, type Link } from '../dom';
import { allValid, createForm, field, submit, type Field } from '../forms';
import { vehicleName, when } from '../labels';
import { loadable } from '../loading';
import { explain, type Notifier } from '../notifier';
import { deadEnd, details, zoneLabel } from '../pieces';
import { links, type SignedInContext } from '../routes';
import { countdownNotices } from './countdown';
import { ReservationWatch } from './reservationWatch';
import { followClaim, ticker, type TripScreens } from './tripPieces';

type ReservationScreens = Pick<TripScreens, 'reservations' | 'rides' | 'trips' | 'zones' | 'notifier' | 'clock' | 'scheduler'>;

export function reservationScreen(screens: ReservationScreens, context: SignedInContext): HTMLElement {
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
      return deadEnd([h('p', {}, 'No tienes ninguna reserva activa.')], { link: links.vehicles(), label: 'Buscar un vehículo' });
    },
  });
}

const DOUBT = 'El servicio está tardando en responder. Estamos comprobando si el viaje ha empezado…';

interface PanelOptions {
  screens: ReservationScreens;
  context: SignedInContext;
  reservation: ActiveReservation;
}

class ReservationPanel {
  readonly element: HTMLElement;
  private content = card();
  /** Se aborta al salir y también cuando la reserva se cierra: el reloj y las consultas dejan de tener sentido. */
  private closed: AbortController;
  private reservation: ActiveReservation;
  private readonly watch: ReservationWatch;

  constructor(private readonly options: PanelOptions) {
    this.reservation = options.reservation;
    this.closed = abortableWithin(options.context.signal);
    this.watch = new ReservationWatch(
      { screens: options.screens, onFocusLost: () => this.content.focus(), onClosed: (closure) => this.close(closure) },
      this.watched(),
    );
    this.element = h('div', {}, this.watch.status, this.watch.retry, this.content);
    this.paint();
  }

  private watched() {
    return { reservation: this.reservation, signal: this.closed.signal };
  }

  private paint(): void {
    const { reservation } = this;
    const { zoneId, expiresAt } = reservation;
    const { clock, scheduler, zones } = this.options.screens;
    const secondsLeft = () => remaining(expiresAt, clock.now());
    const noticeAt = countdownNotices(secondsLeft());
    const reason = reasonField();
    this.show(
      h('h2', {}, vehicleName(reservation)),
      ticker({
        label: 'Tiempo restante',
        seconds: secondsLeft,
        onTick: (seconds) => this.watch.sayCountdown(noticeAt(seconds)),
        scheduler,
        signal: this.closed.signal,
      }),
      details([
        ['Zona', zoneLabel(zones, zoneId, this.closed.signal)],
        ['Caduca', when(expiresAt)],
      ]),
      h('button', { type: 'button', class: 'primary', onclick: () => void this.start() }, 'Empezar viaje'),
      createForm(
        () => void this.cancel(reason),
        reason.element,
        h('button', { type: 'submit', class: 'danger' }, 'Cancelar reserva'),
      ),
    );
  }

  /**
   * Siempre en una ficha nueva: la anterior puede seguir bloqueada por un viaje que se estaba empezando, y lo que se pusiera
   * en ella parecería activo sin hacer nada.
   */
  private show(...children: Child[]): void {
    const next = card(...children);
    this.content.replaceWith(next);
    this.content = next;
  }

  private async start(): Promise<void> {
    const { screens, context } = this.options;
    const { rides } = screens;
    const { closed } = this;
    const notifier = this.notifierOf(this.reservation);
    const { vehicleId, reservationId } = this.reservation;
    const send = async (sayMeanwhile: (text: string) => void) => {
      const options = { signal: context.signal, onDoubt: () => sayMeanwhile(DOUBT) };
      const result = await rides.start(context.session.userId, { vehicleId, reservationId }, options);
      return followClaim(result, { vehicleId, notifier, go: (link) => this.leaveFor(link) });
    };
    const refusal = await submit({ form: this.content, fields: {}, notifier }, () => this.watch.during(send));
    if (!closed.signal.aborted && refusal?.problem.kind === 'invalid-state-transition') {
      void this.watch.recheck();
    }
  }

  private async cancel(written: Field): Promise<void> {
    const { screens, context } = this.options;
    const reason = written.control.value.trim() || undefined;
    if (!allValid([[written, reason === undefined ? null : cancellationReasonProblem(reason)]])) {
      return;
    }
    const { closed, reservation } = this;
    const closure = await submit({ form: this.content, fields: { reason: written }, notifier: this.notifierOf(reservation) }, () =>
      this.watch.during(() => screens.reservations.cancel(reservation, reason, { signal: context.signal })),
    );
    // Entretanto se ha podido salir de la pantalla, o la vigilancia ha visto antes cómo ha acabado.
    if (closed.signal.aborted) {
      return;
    }
    // Se cierra con los controles ya desbloqueados: si no, el foco volvería a un botón que ya no está y se perdería.
    if (closure?.kind === 'cancelled' && !closure.bySystem) {
      screens.notifier.ok('Reserva cancelada.');
      this.leaveFor(links.vehicles());
    } else if (closure) {
      this.close(closure);
    } else {
      void this.watch.recheck();
    }
  }

  /** Si otra reserva ha sustituido a esta, sus errores no se enseñan: parecerían de la nueva. */
  private notifierOf(reservation: ActiveReservation): Pick<Notifier, 'ok' | 'error' | 'clear'> {
    const { notifier } = this.options.screens;
    return {
      ok: (message) => notifier.ok(message),
      clear: () => notifier.clear(),
      error: (error) => (this.reservation === reservation ? notifier.error(error) : void explain(error)),
    };
  }

  private close(closure: Closure): void {
    this.closed.abort();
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
    this.closed = abortableWithin(this.options.context.signal);
    this.paint();
    this.watch.start(this.watched());
    this.watch.say('La reserva anterior ya no estaba activa. Esta es otra que tienes en marcha.');
    this.content.focus();
  }

  private showEnd(text: string): void {
    const hadFocus = this.content.contains(document.activeElement);
    this.watch.say(text);
    this.show(h('a', { href: links.vehicles() }, 'Buscar otro vehículo'));
    if (hadFocus) {
      this.content.focus();
    }
  }

  /** Sin dejar en el historial una reserva que ya no está. */
  private leaveFor(link: Link): void {
    this.options.context.navigation.replaceWith(link);
  }
}

function card(...children: Child[]): HTMLElement {
  return h('div', { class: 'card trip-panel', tabindex: -1 }, ...children);
}

function reasonField(): Field {
  return field({
    id: 'reservation-reason',
    label: 'Motivo de la cancelación (opcional)',
    control: h('input', { type: 'text', autocomplete: 'off' }),
  });
}

function closureText(closure: Extract<Closure, { kind: 'expired' | 'cancelled' }>): string {
  if (closure.kind === 'expired') {
    return 'La reserva ha caducado y el vehículo vuelve a estar libre.';
  }
  // El motivo es técnico y las dos causas son posibles: no se afirma ninguna.
  return closure.bySystem
    ? 'El sistema ha cancelado la reserva: el vehículo ha dejado de estar disponible o has empezado un viaje con otro.'
    : 'La reserva está cancelada.';
}
