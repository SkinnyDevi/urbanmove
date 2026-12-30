/** El CSS se carga para toda la app: el de estas pantallas solo puede tocar sus propias clases. */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { expect, it } from 'vitest';

const FILE = join(dirname(fileURLToPath(import.meta.url)), '../../../src/interfaces/ui/activity/activity.css');

it('every selector starts from a class of these screens', () => {
  const css = readFileSync(FILE, 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  const selectors = [...css.matchAll(/([^{}]+)\{/g)].flatMap(([, list]) => list.split(',').map((selector) => selector.trim()));

  expect(selectors.length).toBeGreaterThan(0);
  expect(selectors.filter((selector) => !selector.startsWith('.activity-'))).toEqual([]);
});
