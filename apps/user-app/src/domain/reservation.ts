/** Reserva de 15 minutos: un tipo por estado, para que no exista una reserva activa y cancelada a la vez. */
import type { VehicleType } from './fleet';
import { textProblem } from './validation';

interface ReservationDetails {
  reservationId: string;
  vehicleId: string;
  vehicleType: VehicleType;
  userId: string;
  zoneId: string;
  reservedAt: string;
  expiresAt: string;
}

export interface ActiveReservation extends ReservationDetails {
  status: 'ACTIVE';
  cancelledAt: null;
  cancellationReason: null;
  expiredAt: null;
  convertedAt: null;
  rideId: null;
}

export interface CancelledReservation extends ReservationDetails {
  status: 'CANCELLED';
  cancelledAt: string;
  cancellationReason: string | null;
  expiredAt: null;
  convertedAt: null;
  rideId: string | null;
}

export interface ExpiredReservation extends ReservationDetails {
  status: 'EXPIRED';
  cancelledAt: null;
  cancellationReason: null;
  expiredAt: string;
  convertedAt: null;
  rideId: null;
}

export interface ConvertedReservation extends ReservationDetails {
  status: 'CONVERTED';
  cancelledAt: null;
  cancellationReason: null;
  expiredAt: null;
  convertedAt: string;
  rideId: string;
}

export type Reservation = ActiveReservation | CancelledReservation | ExpiredReservation | ConvertedReservation;
export type ReservationStatus = Reservation['status'];

const SYSTEM_COMPENSATION = 'SYSTEM_COMPENSATION:';
const REASON_LIMITS = { min: 1, max: 280 };

/** Segundos enteros que quedan hasta la hora de caducidad; 0 cuando ya ha vencido, igual que decide el servicio. */
export function remaining(expiresAt: string, now: Date): number {
  return Math.max(0, Math.ceil((new Date(expiresAt).getTime() - now.getTime()) / 1000));
}

export function isActiveReservation(reservation: Reservation): reservation is ActiveReservation {
  return reservation.status === 'ACTIVE';
}

/** La canceló el sistema al compensar una carrera con un viaje: su motivo es técnico y no se enseña. */
export function cancelledBySystem({ cancellationReason }: Pick<Reservation, 'cancellationReason'>): boolean {
  return cancellationReason?.startsWith(SYSTEM_COMPENSATION) ?? false;
}

/** El motivo es opcional: se valida solo si la persona ha escrito alguno, y recortado, como hace reservations. */
export function cancellationReasonProblem(reason: string): string | null {
  const trimmed = reason.trim();
  return trimmed.startsWith(SYSTEM_COMPENSATION) ? 'Ese motivo está reservado para el sistema' : textProblem(trimmed, REASON_LIMITS);
}
