/** Aviso dentro del propio formulario, para lo que se explica mejor junto a los campos que arriba de la página. */
import { h, replaceChildren, type Child } from '../dom';
import { explain, supportCode } from '../notifier';

export interface FormAlert {
  element: HTMLElement;
  show(...content: Child[]): void;
  /** El motivo de un error, con su código de soporte. Si además hay algo que añadir, va detrás del motivo. */
  showError(error: unknown, ...more: Child[]): void;
  clear(): void;
}

/** Se anuncia al momento y sigue ahí hasta el siguiente intento: el elemento está siempre en la página, aunque vacío. */
export function formAlert(): FormAlert {
  const element = h('div', { class: 'form-alert', role: 'alert' });
  const show = (...content: Child[]) => {
    replaceChildren(element, ...content);
    if (element.hasChildNodes()) {
      // En un móvil puede quedar fuera de la vista: al enviar con Intro, o bajo los botones que se acaban de pulsar.
      element.scrollIntoView({ block: 'nearest' });
    }
  };
  return {
    element,
    show,
    showError: (error, ...more) => {
      const notice = explain(error);
      if (notice) {
        show(h('p', {}, notice.message), ...more, supportCode(notice.correlationId));
      }
    },
    clear: () => show(),
  };
}
