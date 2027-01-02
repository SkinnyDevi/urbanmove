/** Búsqueda del elemento activo en un listado con retraso: sigue el cursor y confirma cada candidato por id. */
import type { Page } from '../domain/fleet';
import { ApiError, UserFacingError } from './apiError';
import type { Scheduler } from './ports/devicePorts';
import { sleep } from './waiting';

/** Cota de páginas: reservations examina 500 elementos por llamada y puede devolver páginas vacías con cursor. */
const MAX_PAGES = 20;
const RETRY_PAUSES_MS = [500, 1000, 2000];

export interface ActiveSearch<T, Active extends T> {
  /** Id que se conoce por otra vía: se consulta primero, porque el listado puede no incluirlo todavía. */
  knownId?: string;
  page(cursor: string | undefined): Promise<Page<T>>;
  idOf(item: T): string;
  /** Lectura consistente, la única que decide si el elemento sigue activo. */
  byId(id: string): Promise<T>;
  isActive(item: T): item is Active;
}

/** Si no puede recorrer el listado entero lanza un error: responder null sería afirmar que no hay ninguno. */
export async function findActive<T, Active extends T>(search: ActiveSearch<T, Active>): Promise<Active | null> {
  const known = search.knownId === undefined ? null : await confirm(search, search.knownId);
  if (known) {
    return known;
  }
  let cursor: string | undefined;
  for (let visited = 0; visited < MAX_PAGES; visited++) {
    const page = await search.page(cursor);
    for (const candidate of page.items) {
      const active = await confirm(search, search.idOf(candidate));
      if (active) {
        return active;
      }
    }
    if (!page.nextCursor) {
      return null;
    }
    cursor = page.nextCursor;
  }
  throw new UserFacingError('No se ha podido comprobar si tienes un viaje o una reserva en curso. Inténtalo de nuevo.');
}

/** Repite la búsqueda unas pocas veces, para cuando se sabe que existe pero el listado aún no lo muestra. */
export async function retryUntilFound<T>(
  find: () => Promise<T | null>,
  scheduler: Scheduler,
  signal?: AbortSignal,
): Promise<T | null> {
  for (const pause of RETRY_PAUSES_MS) {
    const found = await find();
    if (found) {
      return found;
    }
    await sleep(scheduler, pause, signal);
  }
  return find();
}

/** Un 404 o un 403 solo dicen que ese id no es el que se busca; con cualquier otro error no se sabe, y se propaga. */
async function confirm<T, Active extends T>(search: ActiveSearch<T, Active>, id: string): Promise<Active | null> {
  try {
    const item = await search.byId(id);
    return search.isActive(item) ? item : null;
  } catch (error) {
    if (error instanceof ApiError && (error.status === 404 || error.status === 403)) {
      return null;
    }
    throw error;
  }
}
