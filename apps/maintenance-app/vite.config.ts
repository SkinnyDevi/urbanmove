/** Vite: en desarrollo, /api/<servicio> se reenvía al puerto local de cada servicio (igual que hace nginx en Docker). */
import { defineConfig } from 'vitest/config';

const SERVICES: Record<string, number> = {
  availability: 8082,
  zones: 8083,
  maintenance: 8084,
  relocation: 8085,
  telemetry: 8086,
  identity: 8091,
};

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
    environment: 'jsdom',
    include: ['test/**/*.test.ts'],
  },
});
