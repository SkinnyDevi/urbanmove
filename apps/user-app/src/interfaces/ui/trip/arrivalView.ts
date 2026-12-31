/** Pantalla de inicio: averigua qué tiene la persona en marcha y la lleva allí. */
import { h } from '../dom';
import { loadable } from '../loading';
import { links, type SignedInContext } from '../routes';
import { nothingHere, tripLink, type TripScreens } from './tripPieces';

const USUAL = 'Antes de seguir, comprobamos si tienes un viaje o una reserva en curso.';
const LATE =
  'Puede que lo que acabas de pedir se haya hecho sin que nos llegara la respuesta. ' +
  'Lo comprobamos antes de seguir: puede tardar hasta un minuto.';

export function arrivalScreen({ expected }: Pick<TripScreens, 'expected'>, context: SignedInContext): HTMLElement {
  const { session, signal, navigation } = context;
  return h(
    'div',
    {},
    expected.isExpectedBy(session.userId) ? nothingHere(LATE, links.history(), 'Ver mi historial mientras tanto') : h('p', {}, USUAL),
    loadable({
      signal,
      load: (options) => expected.whereabouts(session.userId, options),
      render: (trip) => {
        navigation.replaceWith(tripLink(trip));
        return null;
      },
    }),
  );
}
