/** Pantalla de inicio: averigua qué tiene la persona en marcha y la lleva allí. */
import { meets } from '../../../application/expectedTrip';
import { h } from '../dom';
import { loadable } from '../loading';
import { deadEnd } from '../pieces';
import { links, type SignedInContext } from '../routes';
import { tripLink, type TripScreens } from './tripPieces';

const USUAL = 'Antes de seguir, comprobamos si tienes un viaje o una reserva en curso.';
const LATE =
  'Puede que lo que acabas de pedir se haya hecho sin que nos llegara la respuesta. ' +
  'Lo comprobamos antes de seguir: puede tardar hasta un minuto.';
const MISSING = 'No consta que se hiciera lo último que pediste. Puedes volver a intentarlo.';

export function arrivalScreen({ expected, notifier }: Pick<TripScreens, 'expected' | 'notifier'>, context: SignedInContext): HTMLElement {
  const { session, signal, navigation } = context;
  // Se mira al llegar: cuando termine la espera ya no se esperará nada.
  const goal = expected.goalOf(session.userId);
  return h(
    'div',
    {},
    goal ? deadEnd([h('p', {}, LATE)], { link: links.history(), label: 'Ver mi historial mientras tanto' }) : h('p', {}, USUAL),
    loadable({
      signal,
      load: (options) => expected.whereabouts(session.userId, options),
      render: (trip) => {
        if (goal && !meets(trip, goal)) {
          notifier.ok(MISSING);
        }
        navigation.replaceWith(tripLink(trip));
        return null;
      },
    }),
  );
}
