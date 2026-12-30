/** Carga de los datos de una pantalla, igual en todas: cargando, error con «Reintentar», lista vacía y «Cargar más». */
import type { RequestOptions } from '../../application/ports/devicePorts';
import type { Page } from '../../domain/fleet';
import { h, replaceChildren, type Child } from './dom';
import { explain } from './notifier';

export interface Loadable<T> {
  load(options: RequestOptions): Promise<T>;
  render(value: T): Child;
  /** La de la pantalla: al abortarse se cancela la carga y ya no se pinta nada. */
  signal: AbortSignal;
}

export interface PagedList<T> {
  /** `cursor` es undefined en la primera página. */
  page(cursor: string | undefined, options: RequestOptions): Promise<Page<T>>;
  item(value: T): HTMLLIElement;
  /** Qué decir cuando no hay ninguno. */
  empty: string;
  signal: AbortSignal;
}

/** Cómo queda la pantalla tras una carga que ha ido bien. */
interface Loaded {
  message: string;
  hasMore: boolean;
  /** Adónde va el foco si estaba en el botón y este desaparece. */
  focus: HTMLElement;
}

/** Con un filtro, un listado puede devolver páginas vacías con cursor: se siguen unas cuantas antes de preguntar. */
const MAX_EMPTY_PAGES = 10;

/** Datos que se cargan una vez, como el detalle de un viaje. */
export function loadable<T>({ load, render, signal }: Loadable<T>): HTMLElement {
  const content = h('div', { tabindex: -1 });
  return loadingArea(content, signal, async () => {
    const value = await load({ signal });
    return () => {
      replaceChildren(content, render(value));
      return { message: '', hasMore: false, focus: content };
    };
  });
}

/**
 * Listado por páginas. Para cambiar de filtro se crea otro y se sustituye. Cada lista necesita entonces una señal propia, que
 * se aborte al sustituirla además de al dejar la pantalla: solo con la de la pantalla, la sustituida seguiría pidiendo.
 */
export function pagedList<T>({ page, item, empty, signal }: PagedList<T>): HTMLElement {
  const list = h('ul', { class: 'list', tabindex: -1 });
  let cursor: string | undefined;
  let isFirstLoad = true;
  const nextPage = async (): Promise<Page<T>> => {
    for (let visited = 1; ; visited++) {
      const found = await page(cursor, { signal });
      if (found.items.length > 0 || !found.nextCursor || visited === MAX_EMPTY_PAGES) {
        return found;
      }
      // No tiene nada que pintar, así que se puede dar por vista: si falla la siguiente, se reintenta esa.
      cursor = found.nextCursor;
    }
  };
  const add = ({ items, nextCursor }: Page<T>): Loaded => {
    const added = items.map(item);
    added[0]?.setAttribute('tabindex', '-1');
    list.append(...added);
    const hasMore = Boolean(nextCursor);
    const news = outcome({ added: added.length, shown: list.children.length, hasMore, empty });
    // Los primeros elementos no hay que contarlos: aún no se ha pulsado «Cargar más».
    const message = isFirstLoad && added.length > 0 ? '' : news;
    // Al final: si un elemento no se puede pintar, al reintentar se vuelve a pedir esta misma página.
    cursor = nextCursor ?? undefined;
    isFirstLoad = false;
    return { message, hasMore, focus: added[0] ?? list };
  };
  return loadingArea(list, signal, async () => {
    const found = await nextPage();
    return () => add(found);
  });
}

interface PageOutcome {
  added: number;
  /** Los que hay en la lista, contando los añadidos. */
  shown: number;
  hasMore: boolean;
  empty: string;
}

/** Qué ha pasado al cargar una página, para quien no ve crecer la lista. */
function outcome({ added, shown, hasMore, empty }: PageOutcome): string {
  if (added > 0) {
    return added === 1 ? 'Se ha añadido 1 elemento.' : `Se han añadido ${added} elementos.`;
  }
  if (hasMore) {
    return `De momento no aparece nada${shown > 0 ? ' más' : ''}. Puedes seguir buscando.`;
  }
  return shown > 0 ? 'No hay más.' : empty;
}

/**
 * Contenido con su línea de estado y su botón. `load` trae los datos y devuelve cómo pintarlos, que solo se usa si la
 * pantalla sigue abierta. El botón es siempre el mismo y no se deshabilita al pulsarlo, para que conserve el foco.
 */
function loadingArea(content: HTMLElement, signal: AbortSignal, load: () => Promise<() => Loaded>): HTMLElement {
  const status = h('div', { class: 'load-status', role: 'status' });
  const button = h('button', { type: 'button', class: 'secondary', hidden: true, onclick: () => void run() });
  let running = false;
  const run = async (): Promise<void> => {
    if (running) {
      return;
    }
    running = true;
    button.setAttribute('aria-disabled', 'true');
    // Deja que la pantalla se ponga en la página, para que «Cargando…» sea un cambio de esta zona y no su texto inicial.
    await Promise.resolve();
    replaceChildren(status, 'Cargando…');
    try {
      const paint = await load();
      if (!signal.aborted) {
        settleOn(paint(), status, button);
      }
    } catch (error) {
      if (!signal.aborted) {
        offerRetry(error, status, button);
      }
    }
    button.removeAttribute('aria-disabled');
    running = false;
  };
  void run();
  return h('div', { class: 'loading-area' }, content, status, button);
}

function settleOn({ message, hasMore, focus }: Loaded, status: HTMLElement, button: HTMLButtonElement): void {
  const hadFocus = document.activeElement === button;
  replaceChildren(status, message);
  button.textContent = 'Cargar más';
  button.hidden = !hasMore;
  if (hadFocus && !hasMore) {
    focus.focus();
  }
}

function offerRetry(error: unknown, status: HTMLElement, button: HTMLButtonElement): void {
  const notice = explain(error);
  replaceChildren(
    status,
    notice && h('p', { class: 'load-error' }, notice.message),
    notice?.correlationId ? h('small', {}, `Código para soporte: ${notice.correlationId}`) : null,
  );
  button.textContent = 'Reintentar';
  button.hidden = notice === null;
}
