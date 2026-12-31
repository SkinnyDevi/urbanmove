/** El orden de las features en `main`, con la app de verdad. Va aparte porque cada app arrancada sigue atenta a la dirección. */
import { expect, it, vi } from 'vitest';
import { jwt, USER_ID } from '../fixtures';

it('a pending closure cannot be finished while a ride may still appear', async () => {
  const now = Date.now();
  const marked = `urbanmove.user.closure.${USER_ID}`;
  sessionStorage.setItem('urbanmove.user.token', jwt({ exp: Math.floor(now / 1000) + 3600 }));
  sessionStorage.setItem('urbanmove.user.pendingTrip', JSON.stringify({ userId: USER_ID, goal: 'riding', until: now + 20_000 }));
  // Node 26 tapa el localStorage de jsdom con el suyo, que está vacío.
  vi.stubGlobal('localStorage', { getItem: (key: string) => (key === marked ? 'pending' : null) });
  vi.stubGlobal('fetch', () => new Promise(() => {}));
  location.hash = '#/perfil';
  const root = document.createElement('div');
  root.id = 'app';
  document.body.append(root);

  await import('../../src/main');

  // Es el navegador quien avisa de la redirección, y jsdom lo hace con un temporizador de verdad.
  await vi.waitFor(() => expect(root.querySelector('main h1')?.textContent).toBe('Tu trayecto'));
  expect(root.textContent).not.toContain('Terminar la baja');
});
