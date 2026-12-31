/** Historial: viajes y actividad, cada uno por su lado. */
import { afterEach, describe, expect, it } from 'vitest';
import type { ActivityQuery } from '../../../src/application/ports/activityPorts';
import type { RequestOptions } from '../../../src/application/ports/devicePorts';
import type { TripQuery } from '../../../src/application/ports/tripPorts';
import type { ActivityEvent } from '../../../src/domain/activity';
import type { Page, Zone } from '../../../src/domain/fleet';
import type { Ride, RideStatus } from '../../../src/domain/ride';
import { historyView } from '../../../src/interfaces/ui/activity/historyView';
import { when } from '../../../src/interfaces/ui/labels';
import { settle } from '../../doubles';
import { activeRide, activityEvent, CORRELATION_ID, finishedRide, page, USER_ID } from '../../fixtures';
import { buttonNamed, deferred, factsOf, failure, headingsOf, openScreen, press, zones } from './support';

afterEach(() => document.body.replaceChildren());

const down = () => failure(503, 'dependency-unavailable');

async function open(catalog: { all(options?: RequestOptions): Promise<Zone[]> } = zones) {
  const trips = deferred<Page<Ride>>();
  const events = deferred<Page<ActivityEvent>>();
  const asked: { trips: TripQuery<RideStatus>[]; events: ActivityQuery[] } = { trips: [], events: [] };
  const rides = {
    list: (query: TripQuery<RideStatus>, options?: RequestOptions) => (asked.trips.push(query), trips.request(options?.signal)),
  };
  const activity = {
    ofUser: (query: ActivityQuery, options?: RequestOptions) => (asked.events.push(query), events.request(options?.signal)),
  };
  const screen = await openScreen((context) => historyView({ rides, activity, zones: catalog }, context));
  const [tripsSection, eventsSection] = screen.element.querySelectorAll('section');
  return { ...screen, trips: trips.requests, events: events.requests, asked, tripsSection, eventsSection };
}

describe('history', () => {
  it('asks only for what belongs to the user', async () => {
    const { asked } = await open();

    expect(asked).toEqual({ trips: [{ userId: USER_ID }], events: [{ userId: USER_ID }] });
  });

  it('each section has its name, and before them it warns that both may be late', async () => {
    const { element, tripsSection, eventsSection } = await open();
    const nameOf = (section: HTMLElement) => document.getElementById(section.getAttribute('aria-labelledby')!)?.textContent;

    expect([nameOf(tripsSection), nameOf(eventsSection)]).toEqual(['Viajes', 'Actividad']);
    expect(element.firstElementChild?.textContent).toContain('puede tardar unos segundos en aparecer en tus viajes y en tu actividad');
    expect(element.firstElementChild?.nextElementSibling).toBe(tripsSection);
  });

  it('each ride and each event is a heading below the one of its section', async () => {
    const { element, trips, events } = await open();

    trips[0].answer(page<Ride>([finishedRide()]));
    events[0].answer(page([activityEvent()]));
    await settle();

    const ride = `H3 Patinete · ${when(finishedRide().startedAt)}`;
    expect(headingsOf(element)).toEqual(['H2 Viajes', ride, 'H2 Actividad', 'H3 Viaje terminado']);
  });

  it('shows each ride with its zones by name and the cost that rides gives, and leads to its detail', async () => {
    const { trips, tripsSection } = await open();

    trips[0].answer(page<Ride>([finishedRide({ preliminaryCost: { amount: 99.5, currency: 'EUR' } })]));
    await settle();

    const link = tripsSection.querySelector('li a');
    expect(link?.textContent).toBe(`Patinete · ${when(finishedRide().startedAt)}`);
    expect(link?.getAttribute('href')).toBe('#/historial/viajes/ride-0456');
    expect(factsOf(tripsSection)).toEqual({
      Origen: 'Campus de Tafira (ULPGC)',
      Destino: 'Mesa y López',
      Duración: '22 min 30 s',
      Coste: '99,50\u00a0€',
    });
  });

  it('a ride that has not finished has no cost', async () => {
    const { trips, tripsSection } = await open();

    trips[0].answer(page<Ride>([activeRide()]));
    await settle();

    expect(tripsSection.querySelector('.badge')?.textContent).toBe('En curso');
    expect(factsOf(tripsSection)).toEqual({ Origen: 'Campus de Tafira (ULPGC)' });
  });

  it.each(['trips', 'events'] as const)('loads more %s, without touching the other section', async (which) => {
    const screen = await open();
    screen.trips[0].answer(page<Ride>([finishedRide()], 'c1'));
    screen.events[0].answer(page([activityEvent()], 'c1'));
    await settle();
    const [section, other, label] =
      which === 'trips' ? [screen.tripsSection, screen.eventsSection, 'viajes'] : [screen.eventsSection, screen.tripsSection, 'actividad'];

    await press(buttonNamed(section, `Cargar más ${label}`));
    screen.trips[1]?.answer(page<Ride>([activeRide()]));
    screen.events[1]?.answer(page([activityEvent()]));
    await settle();

    expect([section, other].map((part) => part.querySelectorAll('li').length)).toEqual([2, 1]);
    expect(screen.asked[which]).toEqual([{ userId: USER_ID }, { userId: USER_ID, cursor: 'c1' }]);
  });

  it('says so when there is nothing yet', async () => {
    const { trips, events, tripsSection, eventsSection } = await open();

    trips[0].answer(page<Ride>([]));
    events[0].answer(page<ActivityEvent>([]));
    await settle();

    expect(tripsSection.textContent).toContain('Todavía no has hecho ningún viaje.');
    expect(eventsSection.textContent).toContain('Todavía no hay actividad.');
  });

  it('if the activity fails the rides are still there, and it can be retried', async () => {
    const { trips, events, tripsSection, eventsSection } = await open();
    trips[0].answer(page<Ride>([finishedRide()]));
    events[0].fail(down());
    await settle();
    expect(tripsSection.querySelectorAll('li')).toHaveLength(1);
    expect(eventsSection.textContent).toContain('El servicio no responde');
    expect(eventsSection.textContent).toContain(CORRELATION_ID);

    await press(buttonNamed(eventsSection, 'Reintentar'));
    events[1].answer(page([activityEvent()]));
    await settle();

    expect(eventsSection.querySelectorAll('li')).toHaveLength(1);
  });

  it('if both fail, what each one says and its button tell which list it is', async () => {
    const { trips, events, tripsSection, eventsSection } = await open();

    trips[0].fail(down());
    events[0].fail(down());
    await settle();

    const seen = [tripsSection, eventsSection].map((part) => [
      part.querySelector('.load-error')?.textContent,
      part.querySelector('button')?.getAttribute('aria-label'),
    ]);
    expect(seen).toEqual([
      [expect.stringContaining('la lista de viajes.'), 'Reintentar: lista de viajes'],
      [expect.stringContaining('la lista de actividad.'), 'Reintentar: lista de actividad'],
    ]);
  });

  it('if the rides fail the activity is still there', async () => {
    const { trips, events, tripsSection, eventsSection } = await open();

    trips[0].fail(down());
    events[0].answer(page([activityEvent()]));
    await settle();

    expect(tripsSection.textContent).toContain(CORRELATION_ID);
    expect(eventsSection.querySelectorAll('li')).toHaveLength(1);
  });

  it('does not wait for the zones: shows their identifier until the name arrives', async () => {
    const catalog = deferred<Zone[]>();
    const { trips, tripsSection } = await open({ all: (options) => catalog.request(options?.signal) });
    trips[0].answer(page<Ride>([activeRide()]));
    await settle();
    expect(factsOf(tripsSection)).toEqual({ Origen: 'tafira' });

    catalog.requests[0].answer(await zones.all());
    await settle();

    expect(factsOf(tripsSection)).toEqual({ Origen: 'Campus de Tafira (ULPGC)' });
  });

  it('works without the zones', async () => {
    const { trips, tripsSection } = await open({ all: () => Promise.reject(down()) });

    trips[0].answer(page<Ride>([activeRide()]));
    await settle();

    expect(factsOf(tripsSection)).toEqual({ Origen: 'tafira' });
  });

  it('leaving cancels both requests', async () => {
    const { trips, events, leaving } = await open();

    leaving.abort();

    expect([trips[0].signal?.aborted, events[0].signal?.aborted]).toEqual([true, true]);
  });
});
