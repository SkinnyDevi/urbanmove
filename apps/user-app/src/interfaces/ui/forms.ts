/** Piezas comunes de los formularios: campo con su error accesible y bloqueo de los controles mientras se envía. */
import { h } from './dom';

export type Control = HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement;

export interface FieldOptions {
  /** Único en la página: de él salen el `for` de la etiqueta y los id del error y la ayuda. */
  id: string;
  label: string;
  control: Control;
  hint?: string;
}

export interface Field {
  element: HTMLElement;
  control: Control;
  /** null borra el error. */
  showError(message: string | null): void;
}

export function field({ id, label, control, hint }: FieldOptions): Field {
  const help = hint ? h('p', { id: `${id}-hint`, class: 'hint' }, hint) : null;
  const error = h('p', { id: `${id}-error`, class: 'field-error', hidden: true });
  const showError = (message: string | null) => {
    error.textContent = message ?? '';
    error.hidden = message === null;
    control.setAttribute('aria-invalid', String(message !== null));
    const describedBy = [help?.id, message === null ? undefined : error.id].filter((part) => part !== undefined);
    control.setAttribute('aria-describedby', describedBy.join(' '));
  };
  control.id = id;
  showError(null);
  return { element: h('div', { class: 'field' }, h('label', { for: id }, label), control, help, error), control, showError };
}

/** Enseña a la vez todos los errores, lleva el foco al primero y dice si el formulario se puede enviar. */
export function allValid(checks: ReadonlyArray<readonly [Field, string | null]>): boolean {
  checks.forEach(([checked, problem]) => checked.showError(problem));
  const firstInvalid = checks.find(([, problem]) => problem !== null);
  firstInvalid?.[0].control.focus();
  return firstInvalid === undefined;
}

/** Deshabilita los controles del contenedor mientras dura la tarea; una segunda llamada entretanto no hace nada. */
export async function whileBusy(container: HTMLElement, task: () => Promise<void>): Promise<void> {
  if (container.getAttribute('aria-busy') === 'true') {
    return;
  }
  const focused = document.activeElement;
  const controls = [...container.querySelectorAll<Control | HTMLButtonElement>('button, input, select, textarea')].filter(
    (control) => !control.disabled,
  );
  container.setAttribute('aria-busy', 'true');
  controls.forEach((control) => (control.disabled = true));
  try {
    await task();
  } finally {
    controls.forEach((control) => (control.disabled = false));
    container.removeAttribute('aria-busy');
    // Al deshabilitarlo, el botón pulsado pierde el foco; se devuelve salvo que ya esté en otro sitio.
    if (focused instanceof HTMLElement && container.contains(focused) && document.activeElement === document.body) {
      focused.focus();
    }
  }
}
