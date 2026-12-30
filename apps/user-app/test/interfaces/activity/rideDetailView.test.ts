/** Detalle de un viaje: lo que se enseña y qué pasa si no se puede ver. */
import { afterEach, describe, expect, it } from 'vitest';
import type { Ride } from '../../../src/domain/ride';
import { rideDetailView } from '../../../src/interfaces/ui/activity/rideDetailView';
import { when } from '../../../src/interfaces/ui/labels';
import { settle } from '../../doubles';
import { activeRide, CORRELATION_ID, finishedRide } from '../../fixtures';
import { buttonNamed, factsOf, failure, linksOf, openScreen, press, reader, zones } from './support';

afterEach(() => document.body.replaceChildren());

async function openRide(id = 'ride-0456') {
  const rides = reader<Ride>();
  const screen = await openScreen((context) => rideDetailView({ rides, zones }, context), { params: { id } });
  return { ...screen, ...rides };
}

describe('detail of a ride', () => {
  it('is read by its id and shows where, when, how far and how much', async () => {
    const { element, ids, requests } = await openRide();

    requests[0].answer(finishedRide());
    await settle();

    expect(ids).toEqual(['ride-0456']);
    expect(element.querySelector('h2')?.textContent).toBe('Patinete veh-0042');
    expect(factsOf(element)).toEqual({
      Origen: 'Campus de Tafira (ULPGC)',
      Salida: when(finishedRide().startedAt),
      Destino: 'Mesa y López',
      Llegada: when(finishedRide().finishedAt),
      Duración: '22 min 30 s',
      Distancia: '6,4 km',
      Coste: '4,91\u00a0€',
    });
    expect(linksOf(element)).toEqual(['#/incidencias/nueva?vehiculo=veh-0042']);
  });

  it('the cost is the one that rides gives, whatever the duration', async () => {
    const { element, requests } = await openRide();

    requests[0].answer(finishedRide({ durationSeconds: 60, preliminaryCost: { amount: 77.7, currency: 'EUR' } }));
    await settle();

    expect(factsOf(element).Coste).toBe('77,70\u00a0€');
  });

  it('does not make up the distance, but shows it when it is 0', async () => {
    const [without, none] = [await openRide(), await openRide()];

    without.requests[0].answer(finishedRide({ distanceKm: null }));
    none.requests[0].answer(finishedRide({ distanceKm: 0 }));
    await settle();

    expect(factsOf(without.element)).not.toHaveProperty('Distancia');
    expect(factsOf(none.element).Distancia).toBe('0 km');
  });

  it('an active one says so, has no cost and leads to the ride', async () => {
    const { element, requests } = await openRide();

    requests[0].answer(activeRide());
    await settle();

    expect(element.textContent).toContain('Este viaje sigue en curso');
    expect(Object.keys(factsOf(element))).toEqual(['Origen', 'Salida']);
    expect(linksOf(element)).toContain('#/viaje');
  });

  it.each(['ride-', 'RIDE-1', 'res-0123', 'ride-1/finish', 'ride-1?x=1', `ride-${'a'.repeat(60)}`])('does not ask for %j', async (id) => {
    const { element, ids } = await openRide(id);

    expect(ids).toEqual([]);
    expect(element.querySelector('[role="alert"]')?.textContent).toBe('No existe ningún viaje en esta dirección.');
    expect(linksOf(element)).toEqual(['#/historial']);
  });

  it('accepts the longest id of the contract', async () => {
    const { ids } = await openRide(`ride-${'a'.repeat(59)}`);

    expect(ids).toHaveLength(1);
  });

  it.each([
    [404, 'not-found' as const, 'No existe ningún viaje en esta dirección.'],
    [403, 'forbidden' as const, 'Este viaje no es tuyo, así que no puedes verlo.'],
  ])('a %i is explained, with the code for support and a way out, without retrying', async (status, kind, message) => {
    const { element, requests } = await openRide();

    requests[0].fail(failure(status, kind));
    await settle();

    expect(element.querySelector('[role="alert"]')?.textContent).toBe(message);
    expect(element.textContent).toContain(CORRELATION_ID);
    expect(linksOf(element)).toEqual(['#/historial']);
    expect(buttonNamed(element, 'Reintentar')).toBeUndefined();
  });

  it('any other failure can be retried', async () => {
    const { element, requests } = await openRide();
    requests[0].fail(failure(503, 'dependency-unavailable'));
    await settle();
    expect(element.textContent).toContain(CORRELATION_ID);

    await press(buttonNamed(element, 'Reintentar'));
    requests[1].answer(finishedRide());
    await settle();

    expect(element.querySelector('.badge')?.textContent).toBe('Terminado');
  });

  it('leaving cancels the request', async () => {
    const { requests, leaving } = await openRide();

    leaving.abort();

    expect(requests[0].signal?.aborted).toBe(true);
  });
});
