/** Lo que los formularios de la cuenta añaden al envío común: su resultado y un aviso dentro del propio formulario. */
import { h, replaceChildren, type Child } from '../dom';
import { submit, type Submission } from '../forms';
import { explain } from '../notifier';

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
  const show = (...content: Child[]) => replaceChildren(element, ...content);
  return {
    element,
    show,
    showError: (error, ...more) => {
      const notice = explain(error);
      if (notice) {
        show(h('p', {}, notice.message), ...more, notice.correlationId ? supportCode(notice.correlationId) : null);
      }
    },
    clear: () => show(),
  };
}

export function supportCode(correlationId: string): HTMLElement {
  return h('small', {}, `Código para soporte: ${correlationId}`);
}

/** Como `submit`, pero devuelve lo que ha respondido el envío; undefined si ha fallado, y entonces ya se ha enseñado. */
export async function submitFor<T>(submission: Submission, send: () => Promise<T>): Promise<T | undefined> {
  let result: T | undefined;
  await submit(submission, async () => {
    result = await send();
  });
  return result;
}
