/** Punto de entrada: arranca la app en la página con las tres features. Añadir pantallas no obliga a tocarlo. */
import './styles.css';
import { accountFeature } from './composition/accountFeature';
import { activityFeature } from './composition/activityFeature';
import { startApp } from './composition/app';
import { browserPlatform, createCore } from './composition/core';
import { tripFeature } from './composition/tripFeature';
import { BrowserAddressBar } from './interfaces/ui/router';

const root = document.getElementById('app');
if (!root) {
  throw new Error('The page has no #app element');
}
const address = new BrowserAddressBar(window);
startApp({
  root,
  address,
  core: createCore(browserPlatform(window, address)),
  // El trayecto va primero: terminar una baja a medias mientras se busca un viaje que quizá se creó lo dejaría sin cuenta.
  features: [tripFeature, accountFeature, activityFeature],
});
