/** Piezas comunes del historial y las incidencias: lista de datos, nombre de zona y detalle de algo propio leído por su id. */
import { ApiError } from '../../../application/apiError';
import type { RequestOptions } from '../../../application/ports/devicePorts';
import { zoneName, type ZoneDirectory } from '../../../application/zoneDirectory';
import { h, type Child, type Link } from '../dom';
import { loadable } from '../loading';
import { explain } from '../notifier';

/** Nombres y valores; los que no tienen valor no aparecen. */
export function facts(entries: ReadonlyArray<readonly [name: string, value: Child]>): HTMLElement {
  const known = entries.filter(([, value]) => value !== null && value !== undefined && value !== false);
  return h('dl', {}, ...known.flatMap(([name, value]) => [h('dt', {}, name), h('dd', {}, value)]));
}

export type ZoneLabel = (zoneId: string) => HTMLElement;

/** Enseña el identificador hasta que llega el nombre: si zones va lento o falla, lo demás se ve igual. */
export function zoneLabels(zones: Pick<ZoneDirectory, 'all'>, signal: AbortSignal): ZoneLabel {
  return (zoneId) => {
    const label = h('span', {}, zoneId);
    zones.all({ signal }).then(
      (known) => void (label.textContent = zoneName(known, zoneId)),
      (error: unknown) => void explain(error),
    );
    return label;
  };
}

export interface RecordDetail<T> {
  /** Viene de la dirección, así que no se pide nada hasta comprobar su formato. */
  id: string;
  format: RegExp;
  read(id: string, options: RequestOptions): Promise<T>;
  render(record: T): Child;
  /** Qué decir si no existe y si es de otra persona. */
  texts: { unknown: string; foreign: string };
  back: { link: Link; label: string };
  signal: AbortSignal;
}

/** Que no exista o sea de otra persona es una respuesta definitiva: se explica con una salida, sin ofrecer reintentar. */
export function recordDetail<T>({ id, format, read, render, texts, back, signal }: RecordDetail<T>): HTMLElement {
  if (!format.test(id)) {
    return deadEnd(back, texts.unknown);
  }
  const explainAbsence = (error: unknown) => {
    if (error instanceof ApiError && error.problem.kind === 'not-found') {
      return () => deadEnd(back, texts.unknown, error.correlationId);
    }
    if (error instanceof ApiError && error.problem.kind === 'forbidden') {
      return () => deadEnd(back, texts.foreign, error.correlationId);
    }
    throw error;
  };
  return loadable<() => Child>({
    load: (options) => read(id, options).then((record) => () => render(record), explainAbsence),
    render: (paint) => paint(),
    signal,
  });
}

function deadEnd(back: RecordDetail<unknown>['back'], message: string, correlationId?: string): HTMLElement {
  return h(
    'div',
    { class: 'activity-dead-end' },
    h('p', { role: 'alert' }, message),
    correlationId ? h('small', {}, `Código para soporte: ${correlationId}`) : null,
    h('a', { href: back.link }, back.label),
  );
}
