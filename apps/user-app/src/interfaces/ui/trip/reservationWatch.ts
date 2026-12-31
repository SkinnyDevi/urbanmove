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
  onRetry: () => void;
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

  constructor(private readonly options: WatchOptions) {
    this.retry = h(
      'button',
      { type: 'button', class: 'secondary trip-check', hidden: true, onclick: options.onRetry },
      'Volver a comprobar',
    );
  }

  start(watched: Watched): void {
    watched.signal.addEventListener('abort', () => (this.retry.hidden = true), { once: true });
    void this.follow(watched);
    this.checkOnReturn(watched);
  }

  /** Con null no se toca: reescribir lo mismo cada segundo haría que se volviera a anunciar. */
  say(text: string | null): void {
    if (text !== null) {
      this.status.textContent = text;
    }
  }

  /** Si la consulta ha fallado y se ofrece repetirla, no se está comprobando nada. */
  sayCountdown(notice: string | null): void {
    const isChecking = this.retry.hidden;
    this.say(notice === TIME_UP && !isChecking ? null : notice);
  }

  /** Consulta ya y dice el resultado, porque la persona lo está esperando. */
  recheck(watched: Watched): Promise<void> {
    let isAnswered = false;
    this.say('Comprobando la reserva…');
    return this.follow(watched, {
      checkNow: true,
      onActive: () => {
        if (!isAnswered) {
          isAnswered = true;
          const secondsLeft = remaining(watched.reservation.expiresAt, this.options.screens.clock.now());
          this.say(secondsLeft === 0 ? TIME_UP : 'La reserva sigue activa.');
        }
      },
    });
  }

  /** Llamarla otra vez sustituye a la vigilancia anterior. */
  private async follow(watched: Watched, options: Omit<FollowOptions, 'signal'> = {}): Promise<void> {
    const { screens, onClosed } = this.options;
    this.following.abort();
    this.following = abortableWithin(watched.signal);
    const { signal } = this.following;
    this.retry.hidden = true;
    try {
      onClosed(await screens.reservations.whenClosed(watched.reservation, { ...options, signal }));
    } catch (error) {
      if (!signal.aborted) {
        screens.notifier.error(error);
        this.say('No se ha podido comprobar la reserva.');
        this.retry.hidden = false;
      }
    }
  }

  private checkOnReturn(watched: Watched): void {
    const { clock } = this.options.screens;
    let leftAt = clock.now().getTime();
    const onChange = () => {
      const now = clock.now().getTime();
      if (document.visibilityState === 'hidden') {
        leftAt = now;
      } else if (now - leftAt >= AWAY_MS) {
        void this.follow(watched, { checkNow: true });
      }
    };
    document.addEventListener('visibilitychange', onChange, { signal: watched.signal });
  }
}
