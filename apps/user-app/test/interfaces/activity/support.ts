/** Lo común a los tests de estas pantallas: abrirlas como lo hace el router y leer lo que se ve. */
import { ApiError } from '../../../src/application/apiError';
import type { RequestOptions } from '../../../src/application/ports/devicePorts';
import type { Zone } from '../../../src/domain/fleet';
import { sessionFromToken } from '../../../src/domain/session';
import type { SignedInContext } from '../../../src/interfaces/ui/routes';
import { FakeAddressBar, settle } from '../../doubles';
import { CORRELATION_ID, jwt, zone } from '../../fixtures';

export const ZONES = [zone(), zone({ zoneId: 'mesa-y-lopez', name: 'Mesa y López' })];
export const zones = { all: async (): Promise<Zone[]> => ZONES };

export interface Opening {
  params?: Record<string, string>;
  query?: string;
}

export async function openScreen(build: (context: SignedInContext) => HTMLElement, { params = {}, query = '' }: Opening = {}) {
  const leaving = new AbortController();
  const address = new FakeAddressBar('#/antes');
  const session = sessionFromToken(jwt());
  const element = build({ params, query: new URLSearchParams(query), signal: leaving.signal, navigation: address, session });
  document.body.replaceChildren(element);
  await settle();
  return { element, leaving, address };
}

/** Datos de una tarjeta, por su nombre. */
export function factsOf(card: ParentNode): Record<string, string> {
  return Object.fromEntries([...card.querySelectorAll('dt')].map((name) => [name.textContent, name.nextElementSibling?.textContent ?? '']));
}

/** Petición que se contesta cuando se quiere, y que falla como las de verdad si se aborta. */
export function deferred<T>() {
  const requests: Array<{ signal?: AbortSignal; answer: (value: T) => void; fail: (error: unknown) => void }> = [];
  const request = (signal?: AbortSignal) => new Promise<T>((answer, fail) => requests.push({ signal, answer, fail }));
  return { requests, request };
}

/** Lectura por id que se contesta cuando se quiere y apunta lo que se le pide. */
export function reader<T>() {
  const { requests, request } = deferred<T>();
  const ids: string[] = [];
  return { requests, ids, byId: (id: string, options?: RequestOptions) => (ids.push(id), request(options?.signal)) };
}

export function failure(status: number, kind: 'not-found' | 'forbidden' | 'dependency-unavailable'): ApiError {
  return new ApiError({ status, problem: { kind }, correlationId: CORRELATION_ID });
}

export async function press(element: HTMLElement | null | undefined): Promise<void> {
  element?.focus();
  element?.click();
  await settle();
}

export function buttonNamed(root: ParentNode, name: string): HTMLButtonElement | undefined {
  return [...root.querySelectorAll('button')].find((button) => !button.hidden && button.textContent === name);
}

/** Etiqueta de cada control: vacía si no tiene. */
export function labelsOf(root: ParentNode): string[] {
  return [...root.querySelectorAll<HTMLInputElement>('input, select, textarea')].map((control) => control.labels?.[0]?.textContent ?? '');
}

/** Nivel y texto de cada encabezado, en orden. El h1 lo pone el router. */
export function headingsOf(root: ParentNode): string[] {
  return [...root.querySelectorAll('h1, h2, h3, h4, h5, h6')].map((heading) => `${heading.tagName} ${heading.textContent}`);
}

export function linksOf(root: ParentNode): Array<string | null> {
  return [...root.querySelectorAll('a')].map((link) => link.getAttribute('href'));
}
