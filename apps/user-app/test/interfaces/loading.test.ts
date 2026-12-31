/** Carga de datos en una pantalla: lo que se ve y se anuncia mientras llega, si falla, si no hay nada y si hay más. */
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError, CancelledError } from '../../src/application/apiError';
import type { Page } from '../../src/domain/fleet';
import { h } from '../../src/interfaces/ui/dom';
import { loadable, pagedList } from '../../src/interfaces/ui/loading';
import { settle } from '../doubles';
import { CORRELATION_ID, page } from '../fixtures';

const down = () => new ApiError({ status: 503, problem: { kind: 'dependency-unavailable' }, correlationId: CORRELATION_ID });

afterEach(() => document.body.replaceChildren());

/** Lo que ve la persona: el texto anunciado, el botón (o null si está oculto) y los elementos de la lista. */
function seen(element: HTMLElement) {
  const button = element.querySelector('button')!;
  return {
    status: element.querySelector('[role="status"]')?.textContent,
    button: button.hidden ? null : button.textContent,
    items: [...element.querySelectorAll('li')].map((item) => item.textContent),
  };
}

/** Servicio falso que contesta cuando se le dice. */
function deferred<T>() {
  const requests: Array<{ cursor?: string; signal?: AbortSignal; answer: (value: T) => void; fail: (error: unknown) => void }> = [];
  const request = (cursor?: string, signal?: AbortSignal) =>
    new Promise<T>((answer, fail) => requests.push({ cursor, signal, answer, fail }));
  return { requests, request };
}

describe('data of a screen', () => {
  function open() {
    const { requests, request } = deferred<string>();
    const leaving = new AbortController();
    const element = loadable({
      load: ({ signal }) => request(undefined, signal),
      render: (name: string) => h('p', { class: 'name' }, name),
      signal: leaving.signal,
    });
    document.body.append(element);
    return { element, requests, leaving, name: () => element.querySelector('.name')?.textContent };
  }

  it('says that it is loading once it is in the page, and then shows the data', async () => {
    const { element, requests, name } = open();
    expect(seen(element).status).toBe('');
    await settle();
    expect(seen(element)).toMatchObject({ status: 'Cargando…', button: null });

    requests[0].answer('Laura');
    await settle();

    expect(name()).toBe('Laura');
    expect(seen(element)).toMatchObject({ status: '', button: null });
  });

  it('if it fails says why, with the code for support, and lets the user retry without losing the focus', async () => {
    const { element, requests, name } = open();
    await settle();
    requests[0].fail(down());
    await settle();
    expect(seen(element).status).toContain('El servicio no responde');
    expect(seen(element).status).toContain(CORRELATION_ID);
    expect(seen(element).button).toBe('Reintentar');

    const button = element.querySelector('button')!;
    button.focus();
    button.click();
    button.click();
    await settle();
    expect(requests).toHaveLength(2);
    expect(document.activeElement).toBe(button);
    expect(button.getAttribute('aria-disabled')).toBe('true');
    requests[1].answer('Laura');
    await settle();

    expect(name()).toBe('Laura');
    expect(seen(element)).toMatchObject({ status: '', button: null });
    expect(button.hasAttribute('aria-disabled')).toBe(false);
    expect(document.activeElement).toBe(element.querySelector('.name')?.parentElement);
  });

  it('leaves in the console the error of a screen that cannot paint its data', async () => {
    const logged = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    const bug = new TypeError('x is undefined');
    const element = loadable({
      load: async () => 'Laura',
      render: () => {
        throw bug;
      },
      signal: new AbortController().signal,
    });
    await settle();

    expect(seen(element).status).toContain('Ha ocurrido un error inesperado');
    expect(logged).toHaveBeenCalledWith(bug);
    logged.mockRestore();
  });

  it('paints nothing once the user has left', async () => {
    const [answered, failed] = [open(), open()];
    await settle();
    expect(answered.requests[0].signal).toBe(answered.leaving.signal);
    answered.leaving.abort();
    failed.leaving.abort();

    answered.requests[0].answer('Laura');
    failed.requests[0].fail(new CancelledError());
    await settle();

    expect(answered.name()).toBeUndefined();
    expect(seen(failed.element).button).toBeNull();
  });
});

describe('paged list', () => {
  function open() {
    const { requests, request } = deferred<Page<string>>();
    const leaving = new AbortController();
    const element = pagedList({
      page: (cursor, { signal }) => request(cursor, signal),
      item: (name: string) => h('li', {}, name),
      label: 'viajes',
      empty: 'Todavía no has hecho ningún viaje.',
      signal: leaving.signal,
    });
    document.body.append(element);
    const answer = async (value: Page<string>) => {
      await settle();
      requests.at(-1)?.answer(value);
      await settle();
    };
    const press = async () => {
      const button = element.querySelector('button')!;
      button.focus();
      button.click();
      await settle();
    };
    return { element, requests, leaving, answer, press };
  }

  it('says that there is nothing', async () => {
    const { element, answer } = open();

    await answer(page<string>([]));

    expect(seen(element)).toEqual({ status: 'Todavía no has hecho ningún viaje.', button: null, items: [] });
  });

  it('loads more from the cursor, adding to what there was and keeping the focus in the button', async () => {
    const { element, requests, answer, press } = open();
    await answer(page(['a'], 'c1'));
    expect(seen(element)).toEqual({ status: '', button: 'Cargar más viajes', items: ['a'] });

    await press();
    expect(seen(element)).toEqual({ status: 'Cargando…', button: 'Cargar más viajes', items: ['a'] });
    expect(document.activeElement).toBe(element.querySelector('button'));
    await answer(page(['b'], 'c2'));

    expect(seen(element)).toEqual({ status: 'Se ha añadido 1 elemento a la lista de viajes.', button: 'Cargar más viajes', items: ['a', 'b'] });
    expect(document.activeElement).toBe(element.querySelector('button'));
    expect(element.querySelector('button')?.hasAttribute('aria-disabled')).toBe(false);
    expect(requests.map(({ cursor }) => cursor)).toEqual([undefined, 'c1']);
  });

  it('when there is no more, the focus goes from the button to the first new item', async () => {
    const { element, answer, press } = open();
    await answer(page(['a'], 'c1'));

    await press();
    await answer(page(['b', 'c']));

    expect(seen(element)).toEqual({ status: 'Se han añadido 2 elementos a la lista de viajes.', button: null, items: ['a', 'b', 'c'] });
    const [first, second, third] = element.querySelectorAll('li');
    expect(document.activeElement).toBe(second);
    expect([first, second, third].map((item) => item.getAttribute('tabindex'))).toEqual(['-1', '-1', null]);
  });

  it('when the last page is empty, the focus stays in the list', async () => {
    const { element, answer, press } = open();
    await answer(page(['a'], 'c1'));

    await press();
    await answer(page<string>([]));

    expect(seen(element)).toEqual({ status: 'No hay más.', button: null, items: ['a'] });
    expect(document.activeElement).toBe(element.querySelector('ul'));
  });

  it('does not take the focus from wherever the user has moved it', async () => {
    const { answer, press } = open();
    const search = h('input', {});
    document.body.append(search);
    await answer(page(['a'], 'c1'));

    await press();
    search.focus();
    await answer(page(['b']));

    expect(document.activeElement).toBe(search);
  });

  it.each([
    [['a'], undefined, '1 resultado.'],
    [['a', 'b'], 'c1', '2 resultados, y hay más.'],
    [[], undefined, 'No hay nada.'],
  ])('after changing the filter, says how many there are', async (items: string[], cursor, status) => {
    const element = pagedList({
      page: async () => page(items, cursor),
      item: (name) => h('li', {}, name),
      label: 'viajes',
      empty: 'No hay nada.',
      isNewSearch: true,
      signal: new AbortController().signal,
    });
    await settle();

    expect(seen(element).status).toBe(status);
  });

  it('has a name, so that two lists in the same screen can be told apart', () => {
    expect(open().element.querySelector('ul')?.getAttribute('aria-label')).toBe('viajes');
  });

  it('goes through the empty pages that have a cursor', async () => {
    const { element, requests, answer } = open();

    await answer(page<string>([], 'c1'));
    await answer(page<string>([], 'c2'));
    await answer(page(['a']));

    expect(seen(element)).toEqual({ status: '', button: null, items: ['a'] });
    expect(requests.map(({ cursor }) => cursor)).toEqual([undefined, 'c1', 'c2']);
  });

  it('a failure after some empty pages is retried from the one that failed', async () => {
    const { element, requests, answer, press } = open();
    await answer(page<string>([], 'c1'));
    requests[1].fail(down());
    await settle();

    await press();
    await answer(page(['a']));

    expect(seen(element).items).toEqual(['a']);
    expect(requests.map(({ cursor }) => cursor)).toEqual([undefined, 'c1', 'c1']);
  });

  it('after many empty pages asks before going on, without saying that there is nothing', async () => {
    let requests = 0;
    const element = pagedList({
      page: async () => (++requests > 10 ? page(['a']) : page<string>([], 'again')),
      item: (name: string) => h('li', {}, name),
      label: 'viajes',
      empty: 'No hay nada.',
      signal: new AbortController().signal,
    });
    await settle();

    expect(requests).toBe(10);
    expect(seen(element)).toEqual({ status: 'De momento no aparece nada. Puedes seguir buscando.', button: 'Cargar más viajes', items: [] });

    element.querySelector('button')?.click();
    await settle();
    expect(seen(element)).toEqual({ status: 'Se ha añadido 1 elemento a la lista de viajes.', button: null, items: ['a'] });
  });

  it('a page that fails keeps what there was, and is the one that is retried', async () => {
    const { element, requests, answer, press } = open();
    await answer(page(['a'], 'c1'));
    await press();
    requests[1].fail(down());
    await settle();
    expect(seen(element)).toMatchObject({ button: 'Reintentar', items: ['a'] });

    await press();
    await answer(page(['b']));

    expect(seen(element)).toEqual({ status: 'Se ha añadido 1 elemento a la lista de viajes.', button: null, items: ['a', 'b'] });
    expect(requests.map(({ cursor }) => cursor)).toEqual([undefined, 'c1', 'c1']);
    expect(element.querySelector('button')?.hasAttribute('aria-label')).toBe(false);
  });

  it('a page that cannot be painted is neither lost nor repeated when it is retried', async () => {
    const logged = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    const cursors: Array<string | undefined> = [];
    let broken = true;
    const element = pagedList({
      page: async (cursor) => (cursors.push(cursor), cursor === undefined ? page(['a', 'b'], 'c1') : page(['c'])),
      item: (name: string) => {
        if (name === 'b' && broken) {
          throw new TypeError('bug');
        }
        return h('li', {}, name);
      },
      label: 'viajes',
      empty: 'No hay nada.',
      signal: new AbortController().signal,
    });
    await settle();
    expect(seen(element)).toMatchObject({ button: 'Reintentar', items: [] });

    broken = false;
    element.querySelector('button')?.click();
    await settle();
    element.querySelector('button')?.click();
    await settle();

    expect(seen(element).items).toEqual(['a', 'b', 'c']);
    expect(cursors).toEqual([undefined, undefined, 'c1']);
    logged.mockRestore();
  });

  it('when only empty pages arrive after some items, says so and goes on from there', async () => {
    const cursors: Array<string | undefined> = [];
    const element = pagedList({
      page: async (cursor) => (cursors.push(cursor), cursor === undefined ? page(['a'], '0') : page<string>([], `${Number(cursor) + 1}`)),
      item: (name: string) => h('li', {}, name),
      label: 'viajes',
      empty: 'No hay nada.',
      signal: new AbortController().signal,
    });
    await settle();

    element.querySelector('button')?.click();
    await settle();
    expect(seen(element)).toEqual({ status: 'De momento no aparece nada más. Puedes seguir buscando.', button: 'Cargar más viajes', items: ['a'] });
    element.querySelector('button')?.click();
    await settle();

    expect(cursors[11]).toBe('10');
  });
});
