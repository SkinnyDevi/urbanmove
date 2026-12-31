/** La página que el navegador recupera al volver con Atrás, con la app de verdad. Va aparte porque la app arrancada sigue viva. */
import { expect, it, vi } from 'vitest';
import { jwt } from '../fixtures';

const TOKEN = 'urbanmove.user.token';
const pageShown = (persisted: boolean) => window.dispatchEvent(Object.assign(new Event('pageshow'), { persisted }));

it('a page brought back by the browser asks to log in again, and one just loaded does not', async () => {
  sessionStorage.setItem(TOKEN, jwt({ exp: Math.floor(Date.now() / 1000) + 3600 }));
  vi.stubGlobal('localStorage', { getItem: () => null });
  vi.stubGlobal('fetch', () => new Promise(() => {}));
  location.hash = '#/historial';
  const root = document.createElement('div');
  root.id = 'app';
  document.body.append(root);
  const heading = () => root.querySelector('main h1')?.textContent;
  await import('../../src/main');

  pageShown(false);
  await vi.waitFor(() => expect(heading()).toBe('Historial'));

  pageShown(true);
  // Es el navegador quien avisa de la redirección, y jsdom lo hace con un temporizador de verdad.
  await vi.waitFor(() => expect(heading()).toBe('Entrar'));
  expect(sessionStorage.getItem(TOKEN)).toBeNull();
  expect(root.querySelector('.notices')?.textContent).toContain('vuelve a entrar para seguir donde estabas');
});
