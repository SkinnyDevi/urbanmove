/** Avisos de la cuenta atrás de una reserva: pocos, porque el reloj no se anuncia, y siempre con lo que queda de verdad. */

export const TIME_UP = 'Se ha agotado el tiempo. Estamos comprobando la reserva…';
/** Segundos a los que se avisa, de menos a más. */
const MOMENTS = [0, 60, 300];

/**
 * Recibe cada segundo lo que queda y devuelve qué aviso poner, el texto vacío para quitar el anterior, o null para dejar lo
 * que haya. Abierta con poco tiempo no avisa, porque el reloj ya se ve; abierta sin tiempo, sí: se está comprobando.
 */
export function countdownNotices(opening: number): (seconds: number) => string | null {
  let last = opening === 0 ? MOMENTS.length : momentOf(opening);
  return (seconds) => {
    const moment = momentOf(seconds);
    if (moment === last) {
      return null;
    }
    last = moment;
    return moment === MOMENTS.length ? '' : timeLeft(seconds);
  };
}

/** Puesto del aviso que corresponde a esos segundos; el último, uno más que los que hay, es que aún no toca ninguno. */
function momentOf(seconds: number): number {
  const moment = MOMENTS.findIndex((limit) => seconds <= limit);
  return moment === -1 ? MOMENTS.length : moment;
}

/** El reloj puede dar un salto (pestaña dormida, hora corregida), así que no siempre es un minuto exacto. */
function timeLeft(seconds: number): string {
  if (seconds === 0) {
    return TIME_UP;
  }
  const amounts = [count(Math.floor(seconds / 60), 'minuto'), count(seconds % 60, 'segundo')].filter((amount) => amount !== '');
  return `${amounts[0].startsWith('1 ') ? 'Queda' : 'Quedan'} ${amounts.join(' y ')} de reserva.`;
}

function count(amount: number, unit: string): string {
  return amount === 0 ? '' : `${amount} ${unit}${amount === 1 ? '' : 's'}`;
}
