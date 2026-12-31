/** La app de verdad, con sus tres features juntas: una dirección repetida o un fallo al arrancar se ven aquí. */
import { beforeEach, describe, expect, it, vi } from 'vitest';

describe('main', () => {
  beforeEach(() => {
    vi.resetModules();
    sessionStorage.clear();
    document.body.replaceChildren();
  });

  it('starts with the real features, asking for a session', async () => {
    const root = document.createElement('div');
    root.id = 'app';
    document.body.append(root);

    await import('../../src/main');

    // Es el navegador quien avisa de la redirección, y jsdom lo hace con un temporizador de verdad.
    await vi.waitFor(() => expect(root.querySelector('main h1')).not.toBeNull());
    expect(root.querySelector('nav')?.hidden).toBe(true);
  });

  it('says what is wrong if the page has nowhere to paint it', async () => {
    await expect(import('../../src/main')).rejects.toThrow('#app');
  });
});
