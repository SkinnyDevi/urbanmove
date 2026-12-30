/** Casilla para añadir la ubicación a un formulario: se pide al marcarla, se quita al desmarcarla y nunca impide enviar. */
import type { DeviceLocator } from '../../../application/ports/devicePorts';
import type { Location } from '../../../domain/fleet';
import { h } from '../dom';
import { field, type Field } from '../forms';
import type { Notifier } from '../notifier';

export interface LocationFieldOptions {
  id: string;
  locator: DeviceLocator;
  notifier: Pick<Notifier, 'error'>;
  /** La de la pantalla. */
  signal: AbortSignal;
}

export class LocationField {
  readonly field: Field;
  private readonly box = h('input', { type: 'checkbox', onchange: () => this.toggle() });
  private readonly status = h('p', { class: 'hint', role: 'status' });
  private location: Location | undefined;
  /** Búsqueda en marcha. Cada una tiene su señal, que se aborta al abandonarla y al dejar la pantalla. */
  private search = new AbortController();

  constructor(private readonly options: LocationFieldOptions) {
    this.field = field({
      id: options.id,
      label: 'Añadir mi ubicación aproximada (opcional)',
      control: this.box,
      hint: 'Ayuda a encontrar el vehículo. Solo se consulta si marcas la casilla.',
    });
    this.field.element.append(this.status);
    options.signal.addEventListener('abort', () => this.search.abort(), { once: true });
  }

  /** Lo que se va a enviar. Una búsqueda sin terminar se abandona: llegaría tarde y cambiaría los datos de un reintento. */
  take(): Location | undefined {
    if (this.box.checked && !this.location) {
      this.remove('La ubicación no ha llegado a tiempo: la incidencia va sin ella.');
    }
    return this.location;
  }

  private toggle(): void {
    if (this.box.checked) {
      void this.locate();
    } else {
      this.remove('No se enviará la ubicación.');
    }
  }

  private async locate(): Promise<void> {
    const { locator, notifier } = this.options;
    this.search = new AbortController();
    const { signal } = this.search;
    this.status.textContent = 'Buscando tu ubicación. Mientras tanto puedes seguir escribiendo, o enviar sin ella.';
    const found = await locator.locate({ signal }).catch((error: unknown) => {
      notifier.error(error);
      return null;
    });
    if (signal.aborted) {
      return;
    }
    if (!found) {
      this.remove('No se ha podido obtener la ubicación. Puedes enviar la incidencia sin ella o volver a marcar la casilla.');
      return;
    }
    this.location = found;
    this.status.textContent = `Se enviará esta ubicación: ${found.lat}, ${found.lon}. Desmarca la casilla para quitarla.`;
  }

  private remove(explanation: string): void {
    this.search.abort();
    this.location = undefined;
    this.box.checked = false;
    this.status.textContent = explanation;
  }
}
