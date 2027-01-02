/** Hora del servidor estimada con la cabecera Date de las respuestas: el reloj del móvil puede estar mal puesto. */
import type { Clock } from '../application/ports/devicePorts';

/** Date viene en segundos enteros: la hora real está en el segundo que empieza en ese instante. */
const DATE_PRECISION_MS = 1000;

/** Diferencia servidor − dispositivo: se sabe que está entre estos dos valores. */
interface OffsetRange {
  min: number;
  max: number;
}

export class ServerClock implements Clock {
  private range: OffsetRange | null = null;

  /** `localTime` son los milisegundos del reloj del dispositivo. */
  constructor(private readonly localTime: () => number) {}

  now(): Date {
    const offset = this.range ? (this.range.min + this.range.max) / 2 : 0;
    return new Date(this.localTime() + offset);
  }

  isSynchronized(): boolean {
    return this.range !== null;
  }

  /** Instante local, para medir cuándo se envía una petición y cuándo llega su respuesta. */
  localNow(): number {
    return this.localTime();
  }

  /**
   * El servidor puso la fecha entre el envío y la recepción, lo que acota la diferencia. Cada respuesta estrecha el margen;
   * si contradice a las anteriores es que alguien ha cambiado el reloj del dispositivo, y se empieza de nuevo.
   */
  observe(dateHeader: string | null, sentAt: number, receivedAt: number): void {
    const date = dateHeader === null ? NaN : Date.parse(dateHeader);
    if (Number.isNaN(date) || receivedAt < sentAt) {
      return;
    }
    const seen = { min: date - receivedAt, max: date + DATE_PRECISION_MS - sentAt };
    const min = Math.max(seen.min, this.range?.min ?? -Infinity);
    const max = Math.min(seen.max, this.range?.max ?? Infinity);
    this.range = min <= max ? { min, max } : seen;
  }
}
