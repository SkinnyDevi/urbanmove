/** Qué se avisa durante la cuenta atrás, también cuando el reloj no va de segundo en segundo. */
import { describe, expect, it } from 'vitest';
import { countdownNotices, TIME_UP } from '../../../src/interfaces/ui/trip/countdown';

const noticesOf = (opening: number, ...seconds: number[]) => seconds.map(countdownNotices(opening));

describe('countdown notices', () => {
  it('there is one at five minutes, one at one minute and one at zero, and none in between', () => {
    expect(noticesOf(302, 301, 300, 299, 61, 60, 59, 1, 0, 0)).toEqual([
      null,
      'Quedan 5 minutos de reserva.',
      null,
      null,
      'Queda 1 minuto de reserva.',
      null,
      null,
      TIME_UP,
      null,
    ]);
  });

  it.each([
    [299, 'Quedan 4 minutos y 59 segundos de reserva.'],
    [69, 'Queda 1 minuto y 9 segundos de reserva.'],
    [40, 'Quedan 40 segundos de reserva.'],
    [15, 'Quedan 15 segundos de reserva.'],
    [1, 'Queda 1 segundo de reserva.'],
    [0, 'Se ha agotado el tiempo. Estamos comprobando la reserva…'],
  ])('after a leap to %i seconds says what is really left', (seconds, notice) => {
    expect(noticesOf(600, seconds)).toEqual([notice]);
  });

  it('if the clock is corrected and there is time again, takes back what is no longer true', () => {
    expect(noticesOf(1, 0, 240, 600)).toEqual([TIME_UP, 'Quedan 4 minutos de reserva.', '']);
  });

  it('opened with little time says nothing, because it can be seen, but opened without time says that it is being checked', () => {
    expect(noticesOf(250, 249)).toEqual([null]);
    expect(noticesOf(0, 0, 0)).toEqual([TIME_UP, null]);
  });
});
