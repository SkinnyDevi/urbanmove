/** Puertos de lo que ofrece el navegador: hora, esperas, identificadores, almacenamiento y ubicación. */
import type { Location } from '../../domain/fleet';

/** Opciones comunes de toda operación que hace una petición: abortar la señal la cancela con CancelledError. */
export interface RequestOptions {
  signal?: AbortSignal;
}

export interface Clock {
  /** Hora del servidor estimada; la del dispositivo mientras no haya llegado ninguna respuesta. */
  now(): Date;
  /** false mientras solo se conoce la hora del dispositivo, que puede estar mal puesta. */
  isSynchronized(): boolean;
}

export type Cancel = () => void;

export interface Scheduler {
  /** Ejecuta la tarea una vez pasados `ms` milisegundos, por largos que sean, salvo que se cancele antes. */
  after(ms: number, task: () => void): Cancel;
}

/** UUID v4 para Idempotency-Key y X-Correlation-Id. */
export type NewId = () => string;

export interface TokenStore {
  load(): string | null;
  save(token: string): void;
  clear(): void;
}

/** Recuerda, aunque se recargue la página, que una persona empezó su baja y falta terminarla. */
export interface ClosureMarks {
  mark(userId: string): void;
  isMarked(userId: string): boolean;
  clear(userId: string): void;
}

/** Reserva o viaje que se ha pedido sin saber todavía si se creó. */
export interface PendingTrip {
  userId: string;
  goal: 'riding' | 'reserved';
  /** Hora del servidor, en milisegundos y finita, a partir de la cual ya no puede aparecer. */
  until: number;
}

/** Recuerda lo pedido aunque se recargue la página, por persona: en la misma pestaña puede entrar otra y volver la primera. */
export interface PendingTripStore {
  load(userId: string): PendingTrip | null;
  save(pending: PendingTrip): void;
  clear(userId: string): void;
}

export interface DeviceLocator {
  /** null si el navegador no la ofrece (HTTP), la persona la deniega o tarda demasiado: siempre es opcional. */
  locate(options?: RequestOptions): Promise<Location | null>;
}
