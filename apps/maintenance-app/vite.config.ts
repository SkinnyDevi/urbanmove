/** Vite: en desarrollo, /api/<servicio> se reenvía al puerto local de cada servicio (igual que hace nginx en Docker). */
import { configDefaults, defineConfig } from 'vitest/config';

const SERVICES: Record<string, number> = {
  availability: 8082,
  zones: 8083,
  maintenance: 8084,
  relocation: 8085,
  telemetry: 8086,
  identity: 8091,
};

const NODE_TESTS = [
  'test/domain/**/*.test.ts',
  'test/application/**/*.test.ts',
  'test/infrastructure/**/*.test.ts',
];

export default defineConfig({
  server: {
    port: 5173,
    proxy: Object.fromEntries(
      Object.entries(SERVICES).map(([name, port]) => [
        `/api/${name}`,
        { target: `http://localhost:${port}`, rewrite: (path: string) => path.replace(`/api/${name}`, '') },
      ]),
    ),
  },
  test: {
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
          exclude: [...configDefaults.exclude, ...NODE_TESTS],
        },
      },
    ],
  },
});
