/** Vite: en desarrollo, /api/<servicio> se reenvía al puerto local de cada servicio (igual que hará nginx en Docker). */
import { configDefaults, defineConfig } from 'vitest/config';

const SERVICES: Record<string, number> = {
  availability: 8082,
  zones: 8083,
  history: 8088,
  identity: 8091,
  profiles: 8092,
  reservations: 8093,
  rides: 8094,
  incidents: 8095,
};

const CONTRACT_TESTS = 'test/contract/**/*.test.ts';
const NODE_TESTS = [
  'test/domain/**/*.test.ts',
  'test/application/**/*.test.ts',
  'test/architectureBoundaries.test.ts',
  'test/infrastructure/!(browser).test.ts',
];

/** Los tests de contrato leen docs/, que la imagen Docker no ve: solo se ejecutan con `npm run test:contract`. */
export default defineConfig(({ mode }) => ({
  server: {
    port: 5174,
    strictPort: true,
    proxy: Object.fromEntries(
      Object.entries(SERVICES).map(([name, port]) => [
        `/api/${name}`,
        { target: `http://localhost:${port}`, rewrite: (path: string) => path.replace(`/api/${name}`, '') },
      ]),
    ),
  },
  test:
    mode === 'contract'
      ? { environment: 'node', include: [CONTRACT_TESTS] }
      : {
          projects: [
            {
              test: {
                name: 'node',
                environment: 'node',
                include: NODE_TESTS,
              },
            },
            {
              test: {
                name: 'jsdom',
                environment: 'jsdom',
                include: ['test/**/*.test.ts'],
                exclude: [...configDefaults.exclude, CONTRACT_TESTS, ...NODE_TESTS],
              },
            },
          ],
        },
}));
