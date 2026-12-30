/** Pantalla de inicio: averigua qué tiene la persona en marcha y la lleva allí. */
import { h } from '../dom';
import { loadable } from '../loading';
import type { SignedInContext } from '../routes';
import { tripLink, type TripScreens } from './tripPieces';

const USUAL = 'Antes de seguir, comprobamos si tienes un viaje o una reserva en curso.';
const LATE =
  'Puede que lo que acabas de pedir se haya hecho sin que nos llegara la respuesta. ' +
  'Lo comprobamos antes de seguir: puede tardar unos segundos.';

export function arrivalScreen({ expected, notifier }: Pick<TripScreens, 'expected' | 'notifier'>, context: SignedInContext): HTMLElement {
  const { session, signal, navigation } = context;
  return h(
    'div',
    {},
    h('p', {}, expected.isExpectedBy(session.userId) ? LATE : USUAL),
    loadable({
      signal,
      load: (options) => expected.whereabouts(session.userId, options),
      render: (trip) => {
        if (trip.kind !== 'none') {
          // El error que trajo a la persona aquí decía que quizá había fallado, y no ha sido así.
          notifier.clear();
        }
        navigation.replaceWith(tripLink(trip));
        return null;
      },
    }),
  );
}
