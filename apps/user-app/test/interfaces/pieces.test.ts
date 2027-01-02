/** Piezas compartidas: datos con su nombre y zona por su nombre. */
import { describe, expect, it } from 'vitest';
import { ApiError } from '../../src/application/apiError';
import type { Zone } from '../../src/domain/fleet';
import { details, zoneLabel } from '../../src/interfaces/ui/pieces';
import { settle } from '../doubles';
import { CORRELATION_ID, zone } from '../fixtures';

describe('details', () => {
  it('shows each value with its name, and leaves out the ones that are missing but not the zeros', () => {
    const list = details([['Distancia', 0], ['Destino', null], ['Coste', undefined], ['Motivo', false], ['Zona', 'Centro']]);

    expect([...list.children].map(({ tagName, textContent }) => [tagName, textContent])).toEqual([
      ['DT', 'Distancia'],
      ['DD', '0'],
      ['DT', 'Zona'],
      ['DD', 'Centro'],
    ]);
  });
});

describe('zone label', () => {
  const { signal } = new AbortController();
  const known = zone();

  it('shows the id until the name arrives', async () => {
    const label = zoneLabel({ all: async () => [known] }, known.zoneId, signal);
    expect(label.textContent).toBe(known.zoneId);

    await settle();

    expect(label.textContent).toBe(known.name);
  });

  it('keeps the id if the zones fail', async () => {
    const all = async (): Promise<Zone[]> => {
      throw new ApiError({ status: 503, problem: { kind: 'dependency-unavailable' }, correlationId: CORRELATION_ID });
    };
    const label = zoneLabel({ all }, known.zoneId, signal);

    await settle();

    expect(label.textContent).toBe(known.zoneId);
  });

  it('stops waiting when the screen is left', () => {
    const signals: Array<AbortSignal | undefined> = [];

    zoneLabel({ all: async (options) => (signals.push(options?.signal), [known]) }, known.zoneId, signal);

    expect(signals).toEqual([signal]);
  });
});
