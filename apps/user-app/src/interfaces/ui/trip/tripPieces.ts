/** Piezas comunes de las pantallas del trayecto: lo que necesitan, adónde lleva cada resultado, ficha del vehículo y reloj. */
import { vehicleOf, type ActiveTrip, type CurrentTrip, type TripInProgress } from '../../../application/activeTrip';
import type { ApiError } from '../../../application/apiError';
import type { ExpectedTrip } from '../../../application/expectedTrip';
import type { FleetWorkflow } from '../../../application/fleetWorkflow';
import type { Clock, Scheduler } from '../../../application/ports/devicePorts';
import type { ReservationWorkflow } from '../../../application/reservationWorkflow';
import type { RideWorkflow } from '../../../application/rideWorkflow';
import type { ClaimResult } from '../../../application/vehicleClaims';
import { every } from '../../../application/waiting';
import type { ZoneDirectory } from '../../../application/zoneDirectory';
import { h, replaceChildren, type Link } from '../dom';
import { stopwatch } from '../labels';
import type { Notifier } from '../notifier';
import { links } from '../routes';

export interface TripScreens {
  fleet: FleetWorkflow;
  reservations: ReservationWorkflow;
  rides: RideWorkflow;
  expected: ExpectedTrip;
  trips: ActiveTrip;
  zones: ZoneDirectory;
  notifier: Notifier;
  clock: Clock;
  scheduler: Scheduler;
}

export function tripLink(trip: CurrentTrip): Link {
  return { riding: links.ride, reserved: links.reservation, none: links.vehicles }[trip.kind]();
}

const ALREADY: Record<TripInProgress['kind'], string> = {
  riding: 'Ya tenías un viaje en curso con otro vehículo. Es este.',
  reserved: 'Ya tenías una reserva activa de otro vehículo. Es esta.',
};

/** Pasa, por ejemplo, al reservar justo después de un viaje corto, si reservations aún no se ha enterado de él. */
const NOT_FOUND_YET =
  'Según el servicio, ya tienes otra reserva u otro viaje en marcha, pero aún no aparece. ' +
  'Si acabas de terminarlo, espera unos segundos y vuelve a intentarlo.';
const ALREADY_EXISTS: readonly string[] = ['active-reservation-exists', 'active-ride-exists'];

export interface ClaimContext {
  /** El vehículo que se ha pedido. */
  vehicleId: string;
  notifier: Pick<Notifier, 'ok' | 'error'>;
  /** Cómo se deja la pantalla. */
  go(link: Link): void;
}

/**
 * Lleva al trayecto conseguido, o al que ya había. Si no se sabe si lo hay, a la pantalla de inicio, que lo comprueba, y sin
 * enseñar el error: invitaría a repetir lo que quizá se ha hecho. Devuelve el error solo si el servicio lo ha rechazado, y
 * entonces la pantalla sigue abierta.
 */
export function followClaim(result: ClaimResult, { vehicleId, notifier, go }: ClaimContext): ApiError | null {
  switch (result.kind) {
    case 'trip':
      if (vehicleOf(result.trip) !== vehicleId) {
        notifier.ok(ALREADY[result.trip.kind]);
      }
      go(tripLink(result.trip));
      return null;
    case 'unknown':
      if (ALREADY_EXISTS.includes(result.error.problem.kind)) {
        notifier.ok(NOT_FOUND_YET);
      }
      go(links.home());
      return null;
    case 'refused':
      notifier.error(result.error);
      return result.error;
  }
}

export interface TickerOptions {
  label: string;
  /** Segundos que se enseñan ahora mismo. */
  seconds(): number;
  /** Cada segundo, para reaccionar a un momento concreto. Al crearlo no: lo que se escribiera entonces no se anunciaría. */
  onTick?(seconds: number): void;
  scheduler: Scheduler;
  signal: AbortSignal;
}

/** Reloj que cambia cada segundo. `timer` no se anuncia solo: quien usa lector de pantalla lo consulta cuando quiere. */
export function ticker({ label, seconds, onTick, scheduler, signal }: TickerOptions): HTMLElement {
  const time = h('span', { class: 'trip-time', role: 'timer', 'aria-label': label });
  const paint = () => {
    const now = seconds();
    replaceChildren(time, stopwatch(now));
    return now;
  };
  paint();
  every(scheduler, { ms: 1000, signal }, () => {
    const now = paint();
    onTick?.(now);
  });
  return h('p', { class: 'trip-clock' }, h('span', { 'aria-hidden': 'true' }, label), time);
}
