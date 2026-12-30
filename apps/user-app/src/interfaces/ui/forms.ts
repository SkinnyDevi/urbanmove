/** Piezas comunes de los formularios: campo con su error accesible, envío y bloqueo de los controles mientras dura. */
import { ApiError } from '../../application/apiError';
import { knownField } from '../../application/problem';
import { h, type Child } from './dom';
import type { Notifier } from './notifier';

export type Control = HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement;

export interface FieldOptions {
  /** Único en la página: de él salen el `for` de la etiqueta y los id del error y la ayuda. */
  id: string;
  label: string;
  /** Una casilla de verificación va en la misma línea que su etiqueta; los demás, debajo. */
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
  const name = h('label', { for: id }, label);
  const line = control.type === 'checkbox' ? [h('div', { class: 'check' }, control, name)] : [name, control];
  return { element: h('div', { class: 'field' }, ...line, help, error), control, showError };
}

/** Enseña a la vez todos los errores, lleva el foco al primero y dice si el formulario se puede enviar. */
export function allValid(checks: ReadonlyArray<readonly [Field, string | null]>): boolean {
  checks.forEach(([checked, problem]) => checked.showError(problem));
  const firstInvalid = checks.find(([, problem]) => problem !== null);
  firstInvalid?.[0].control.focus();
  return firstInvalid === undefined;
}

/** Formulario que nunca recarga la página: el envío del navegador se anula antes de llamar a `onSubmit`, valide o no. */
export function createForm(onSubmit: (form: HTMLFormElement) => void, ...children: Child[]): HTMLFormElement {
  // La validación del navegador impediría llegar a la de la app y sus mensajes.
  const form = h('form', { novalidate: true }, ...children);
  form.addEventListener('submit', (event) => {
    event.preventDefault();
    onSubmit(form);
  });
  return form;
}

export interface Submission {
  form: HTMLElement;
  /** Los campos por el nombre que tienen en el contrato, en el orden en que se ven. */
  fields: Readonly<Record<string, Field>>;
  notifier: Pick<Notifier, 'error' | 'clear'>;
}

/**
 * Envía el formulario con sus controles bloqueados, sin los errores ni los avisos del intento anterior, y enseña el error, si
 * lo hay: los datos que rechaza el servicio, en sus campos; cualquier otra cosa, o si rechaza algo que no está en el
 * formulario, en un aviso. Devuelve la respuesta, o undefined si ha fallado o ya se estaba enviando.
 */
export async function submit<T>({ form, fields, notifier }: Submission, send: () => Promise<T>): Promise<T | undefined> {
  Object.values(fields).forEach((sent) => sent.showError(null));
  notifier.clear();
  try {
    return await whileBusy(form, send);
  } catch (error) {
    if (!showInFields(error, fields)) {
      notifier.error(error);
    }
    return undefined;
  }
}

/** Devuelve true si todo lo rechazado tenía su campo. El mensaje del servicio está en inglés y no se enseña. */
function showInFields(error: unknown, fields: Readonly<Record<string, Field>>): boolean {
  if (!(error instanceof ApiError) || error.problem.kind !== 'validation') {
    return false;
  }
  const names = error.problem.errors.map((rejected) => knownField(rejected.field, fields));
  const rejected = Object.entries(fields).filter(([name]) => names.includes(name));
  rejected.forEach(([, { showError }]) => showError('El servicio no ha aceptado este dato. Revísalo.'));
  rejected[0]?.[1].control.focus();
  return names.length > 0 && !names.includes(undefined);
}

/** Deshabilita los controles del contenedor mientras dura la tarea; una segunda llamada entretanto no hace nada. */
export async function whileBusy<T>(container: HTMLElement, task: () => Promise<T>): Promise<T | undefined> {
  if (container.getAttribute('aria-busy') === 'true') {
    return undefined;
  }
  const focused = document.activeElement;
  const controls = [...container.querySelectorAll<Control | HTMLButtonElement>('button, input, select, textarea')].filter(
    (control) => !control.disabled,
  );
  container.setAttribute('aria-busy', 'true');
  controls.forEach((control) => (control.disabled = true));
  try {
    return await task();
  } finally {
    controls.forEach((control) => (control.disabled = false));
    container.removeAttribute('aria-busy');
    // Al deshabilitarlo, el botón pulsado pierde el foco; se devuelve salvo que ya esté en otro sitio.
    if (focused instanceof HTMLElement && container.contains(focused) && document.activeElement === document.body) {
      focused.focus();
    }
  }
}
