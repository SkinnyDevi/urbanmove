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
  }
  return trip.kind;
}

/**
 * Una reserva que ya no está activa puede haber acabado por un viaje, y no solo si consta como convertida: uno en otro
 * vehículo la cancela o la da por caducada. El listado tarda en mostrarlo; anotado, `current` ya lo busca por su id. Si no
 * aparece no se sigue, porque la baja borraría el perfil de alguien que quizá está de viaje: el siguiente intento lo mira de nuevo.
 */
async function awaitStartedRide(activeTrip: TripHolder, userId: string, options: RequestOptions): Promise<void> {
  const ride = await activeTrip.awaitRide(userId, options);
  if (!ride) {
    throw new UserFacingError('Tu reserva acaba de terminar. Vuelve a intentarlo.');
  }
  activeTrip.record({ kind: 'riding', ride });
}
