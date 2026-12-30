/** Piezas que comparten las pantallas: datos con su nombre y zona por su nombre. */
import { zoneName, type ZoneDirectory } from '../../application/zoneDirectory';
import { h, replaceChildren, type Child } from './dom';
import { explain } from './notifier';

/** Nombres y valores; los que no tienen valor no aparecen. */
export function details(entries: ReadonlyArray<readonly [name: string, value: Child]>): HTMLDListElement {
  const known = entries.filter(([, value]) => value !== null && value !== undefined && value !== false);
  return h('dl', {}, ...known.flatMap(([name, value]) => [h('dt', {}, name), h('dd', {}, value)]));
}

/** Enseña el identificador hasta que llega el nombre: si zones va lento o falla, lo demás se ve igual. */
export function zoneLabel(zones: Pick<ZoneDirectory, 'all'>, zoneId: string, signal: AbortSignal): HTMLElement {
  const label = h('span', {}, zoneId);
  zones.all({ signal }).then(
    (catalog) => replaceChildren(label, zoneName(catalog, zoneId)),
    // Con el identificador ya puesto no hace falta avisar; `explain` deja en la consola lo que sea un fallo de la app.
    (error: unknown) => void explain(error),
  );
  return label;
}
