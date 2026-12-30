/** Libera la reserva de quien se va a dar de baja, y dice si en realidad tiene un viaje. */
import type { ActiveTrip, CurrentTrip } from './activeTrip';
import { UserFacingError } from './apiError';
import type { RequestOptions } from './ports/devicePorts';

export type TripHolder = Pick<ActiveTrip, 'current' | 'cancel' | 'awaitRide' | 'record'>;

export interface ReservationRelease extends RequestOptions {
  userId: string;
  /** Lo que se acaba de encontrar. */
  trip: CurrentTrip;
  onCancelled(): void;
}

const MAX_CANCELLATIONS = 3;

/** Devuelve `riding` si hay un viaje, que también puede haber empezado entretanto. */
export async function releaseReservation(
  activeTrip: TripHolder,
  { userId, trip: found, onCancelled, signal }: ReservationRelease,
): Promise<'riding' | 'none'> {
  let trip = found;
  for (let attempt = 0; trip.kind === 'reserved'; attempt++) {
    if (attempt === MAX_CANCELLATIONS) {
      throw new UserFacingError('No se ha podido cancelar tu reserva. Inténtalo de nuevo.');
    }
    const { kind } = await activeTrip.cancel(trip.reservation.reservationId, undefined, { signal });
    if (kind === 'cancelled') {
      onCancelled();
    } else {
      await awaitStartedRide(activeTrip, userId, { signal });
    }
    trip = await activeTrip.current(userId, { signal });
    if (kind === 'no-longer-active' && trip.kind === 'none') {
      // Quizá está de viaje y aún no se ve: seguir borraría su perfil. El siguiente intento lo mira de nuevo.
      throw new UserFacingError('Tu reserva acaba de terminar. Vuelve a intentarlo.');
    }
  }
  return trip.kind;
}

/**
 * Una reserva que ya no está activa puede haber acabado por un viaje, y no solo si consta como convertida: uno en otro
 * vehículo la cancela o la da por caducada. El listado tarda en mostrarlo; anotado, `current` ya lo busca por su id.
 */
async function awaitStartedRide(activeTrip: TripHolder, userId: string, options: RequestOptions): Promise<void> {
  const ride = await activeTrip.awaitRide(userId, options);
  if (ride) {
    activeTrip.record({ kind: 'riding', ride });
  }
}
