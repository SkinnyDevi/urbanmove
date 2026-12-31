/** Carga de los datos de una pantalla, igual en todas: cargando, error con «Reintentar», lista vacía y «Cargar más». */
import type { RequestOptions } from '../../application/ports/devicePorts';
import type { Page } from '../../domain/fleet';
import { h, replaceChildren, type Child } from './dom';
import { explain, supportCode } from './notifier';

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
  /** Qué contiene, p. ej. `viajes`: distingue su botón y sus avisos de los de otra lista de la misma pantalla. */
  label: string;
  /** Qué decir cuando no hay ninguno. */
  empty: string;
  /** Sustituye a otra al cambiar de filtro: se anuncia cuántos hay, porque la persona ya estaba en la pantalla. */
  isNewSearch?: boolean;
  signal: AbortSignal;
}

/** Cómo queda la pantalla tras una carga que ha ido bien. */
interface Loaded {
  message: string;
  /** Texto del botón para pedir más, o null si no hay más. */
  more: string | null;
  /** Adónde va el foco si estaba en el botón y este desaparece. */
  focus: HTMLElement;
}

/** Con un filtro, un listado puede devolver páginas vacías con cursor: se siguen unas cuantas antes de preguntar. */
const MAX_EMPTY_PAGES = 10;

/** Datos que se cargan una vez, como el detalle de un viaje. */
export function loadable<T>({ load, render, signal }: Loadable<T>): HTMLElement {
  const content = h('div', { tabindex: -1 });
  return loadingArea({ content, signal }, async () => {
    const value = await load({ signal });
    return () => {
      replaceChildren(content, render(value));
      return { message: '', more: null, focus: content };
    };
  });
}

/**
 * Listado por páginas. Para cambiar de filtro se crea otro y se sustituye. Cada lista necesita entonces una señal propia, que
 * se aborte al sustituirla además de al dejar la pantalla: solo con la de la pantalla, la sustituida seguiría pidiendo.
 */
export function pagedList<T>({ page, item, label, empty, isNewSearch = false, signal }: PagedList<T>): HTMLElement {
  const list = h('ul', { class: 'list', tabindex: -1, 'aria-label': label });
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
    const isOpening = isFirstLoad && added.length > 0;
    const news = outcome({ added: added.length, shown: list.children.length, hasMore, label, empty });
    // Al abrir la pantalla no hay que contar los primeros elementos: nadie ha pedido más ni ha cambiado el filtro.
    const message = !isOpening ? news : isNewSearch ? results(added.length, hasMore) : '';
    // Al final: si un elemento no se puede pintar, al reintentar se vuelve a pedir esta misma página.
    cursor = nextCursor ?? undefined;
    isFirstLoad = false;
    return { message, more: hasMore ? `Cargar más ${label}` : null, focus: added[0] ?? list };
  };
  return loadingArea({ content: list, signal, label }, async () => {
    const found = await nextPage();
    return () => add(found);
  });
}

interface PageOutcome {
  added: number;
  /** Los que hay en la lista, contando los añadidos. */
  shown: number;
  hasMore: boolean;
  label: string;
  empty: string;
}

function results(count: number, hasMore: boolean): string {
  return `${count === 1 ? '1 resultado' : `${count} resultados`}${hasMore ? ', y hay más' : ''}.`;
}

/** Qué ha pasado al cargar una página, para quien no ve crecer la lista. */
function outcome({ added, shown, hasMore, label, empty }: PageOutcome): string {
  if (added > 0) {
    return `${added === 1 ? 'Se ha añadido 1 elemento' : `Se han añadido ${added} elementos`} a la lista de ${label}.`;
  }
  if (hasMore) {
    return `De momento no aparece nada${shown > 0 ? ' más' : ''}. Puedes seguir buscando.`;
  }
  return shown > 0 ? 'No hay más.' : empty;
}

interface LoadingArea {
  content: HTMLElement;
  signal: AbortSignal;
  /** Qué lista es, si en la misma pantalla puede haber más de una. */
  label?: string;
}

/**
 * Contenido con su línea de estado y su botón. `load` trae los datos y devuelve cómo pintarlos, que solo se usa si la
 * pantalla sigue abierta. El botón es siempre el mismo y no se deshabilita al pulsarlo, para que conserve el foco.
 */
function loadingArea({ content, signal, label }: LoadingArea, load: () => Promise<() => Loaded>): HTMLElement {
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
        offerRetry(error, { status, button, label });
      }
    }
    button.removeAttribute('aria-disabled');
    running = false;
  };
  void run();
  return h('div', { class: 'loading-area' }, content, status, button);
}

function settleOn({ message, more, focus }: Loaded, status: HTMLElement, button: HTMLButtonElement): void {
  const hadFocus = document.activeElement === button;
  replaceChildren(status, message);
  button.textContent = more;
  button.removeAttribute('aria-label');
  button.hidden = more === null;
  if (hadFocus && more === null) {
    focus.focus();
  }
}

interface RetryParts {
  status: HTMLElement;
  button: HTMLButtonElement;
  label: string | undefined;
}

function offerRetry(error: unknown, { status, button, label }: RetryParts): void {
  const notice = explain(error);
  replaceChildren(
    status,
    notice && h('p', { class: 'load-error' }, label && `No se ha podido cargar la lista de ${label}. `, notice.message),
    supportCode(notice?.correlationId),
  );
  button.textContent = 'Reintentar';
  if (label) {
    button.setAttribute('aria-label', `Reintentar: lista de ${label}`);
  }
  button.hidden = notice === null;
}
