/** Vigila la reserva que se ve en pantalla y dice en una zona viva lo que se va sabiendo de ella hasta que se cierra. */
import type { Closure, FollowOptions } from '../../../application/reservationWorkflow';
import { abortableWithin } from '../../../application/waiting';
import { remaining, type ActiveReservation } from '../../../domain/reservation';
import { h } from '../dom';
import { TIME_UP } from './countdown';
import type { TripScreens } from './tripPieces';

/** Al volver a la pestaña tras este rato, la reserva puede haber cambiado sin que la app se enterara. */
const AWAY_MS = 30_000;

interface WatchOptions {
  screens: Pick<TripScreens, 'reservations' | 'notifier' | 'clock'>;
  /** El botón de repetir se oculta y el foco se perdería: hay que llevarlo a otro sitio. */
  onFocusLost: () => void;
  onClosed: (closure: Closure) => void;
}

interface Watched {
  reservation: ActiveReservation;
  /** Se aborta al salir y también cuando la reserva se cierra. */
  signal: AbortSignal;
}

export class ReservationWatch {
  readonly status = h('p', { class: 'trip-status', role: 'status' });
  readonly retry: HTMLButtonElement;
  private following = new AbortController();
  /** Lo último que se sabe de la reserva. */
  private latest = '';
  /** Con una acción en marcha, lo que se sepa entretanto espera: lo que importa es en qué queda lo que se ha pedido. */
  private isHeld = false;

  constructor(
    private readonly options: WatchOptions,
    private watched: Watched,
  ) {
    this.retry = h(
      'button',
      { type: 'button', class: 'secondary trip-check', hidden: true, onclick: () => this.checkAgain() },
      'Volver a comprobar',
    );
    this.start(watched);
  }

  /** Deja la anterior y vigila esta. */
  start(watched: Watched): void {
    this.watched = watched;
    const onClosed = () => {
      this.retry.hidden = true;
      this.isHeld = false;
    };
    watched.signal.addEventListener('abort', onClosed, { once: true });
    void this.follow();
    this.checkOnReturn();
  }

  /** Con null se deja lo que haya. */
  say(text: string | null): void {
    if (text === null) {
      return;
    }
    this.latest = text;
    if (!this.isHeld) {
      this.show(this.latest);
    }
  }

  /** Lo que se dice de la acción en marcha se retira cuando termina. */
  async during<T>(task: (sayMeanwhile: (text: string) => void) => Promise<T>): Promise<T> {
    const { signal } = this.watched;
    // Si la reserva ya se ha cerrado, lo que importa es cómo, y la zona es suya o de la que la ha sustituido.
    const unlessClosed = (change: () => void) => (signal.aborted ? undefined : change());
    this.isHeld = true;
    try {
      return await task((text) => unlessClosed(() => this.show(text)));
    } finally {
      unlessClosed(() => {
        this.isHeld = false;
        this.show(this.latest);
      });
    }
  }

  /** Reescribir lo mismo haría que se volviera a anunciar. */
  private show(text: string): void {
    if (this.status.textContent !== text) {
      this.status.textContent = text;
    }
  }

  /** Si la consulta ha fallado y se ofrece repetirla, no se está comprobando nada. */
  sayCountdown(notice: string | null): void {
    const isChecking = this.retry.hidden;
    this.say(notice === TIME_UP && !isChecking ? null : notice);
  }

  private checkAgain(): void {
    // Siempre, porque hay navegadores que no dan el foco al botón que se pulsa con el ratón.
    this.options.onFocusLost();
    void this.recheck();
  }

  /** Consulta ya y dice el resultado: la persona lo está esperando, o acaba de volver y puede haber cambiado. */
  recheck(): Promise<void> {
    const { reservation } = this.watched;
    let isAnswered = false;
    this.say('Comprobando la reserva…');
    return this.follow({
      checkNow: true,
      onActive: () => {
        if (!isAnswered) {
          isAnswered = true;
          const secondsLeft = remaining(reservation.expiresAt, this.options.screens.clock.now());
          this.say(secondsLeft === 0 ? TIME_UP : 'La reserva sigue activa.');
        }
      },
    });
  }

  /** Llamarla otra vez sustituye a la vigilancia anterior. */
  private async follow(options: Omit<FollowOptions, 'signal'> = {}): Promise<void> {
    const { screens, onClosed, onFocusLost } = this.options;
    const { reservation } = this.watched;
    this.following.abort();
    this.following = abortableWithin(this.watched.signal);
    const { signal } = this.following;
    const hadFocus = document.activeElement === this.retry;
    this.retry.hidden = true;
    if (hadFocus) {
      onFocusLost();
    }
    try {
      onClosed(await screens.reservations.whenClosed(reservation, { ...options, signal }));
    } catch (error) {
      if (!signal.aborted) {
        screens.notifier.error(error);
        this.say('No se ha podido comprobar la reserva.');
        this.retry.hidden = false;
      }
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
        void this.recheck();
      }
    };
    document.addEventListener('visibilitychange', onChange, { signal: this.watched.signal });
  }
}
