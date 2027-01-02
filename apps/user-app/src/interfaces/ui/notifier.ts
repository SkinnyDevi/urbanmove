/** Avisos en pantalla; los errores muestran el correlationId para buscar la petición en los logs de los servicios. */
import { errorNotice, type ErrorNotice } from '../../application/apiError';
import type { Cancel, Scheduler } from '../../application/ports/devicePorts';
import { h } from './dom';

type NoticeKind = 'ok' | 'error';

/** Los errores no se cierran solos: hay que poder copiar el código de soporte. */
const OK_VISIBLE_MS = 5000;
const MAX_VISIBLE = 3;

/** Qué enseñar de un error, o null si nada; uno inesperado es un fallo de programación y se deja en la consola. */
export function explain(error: unknown): ErrorNotice | null {
  const notice = errorNotice(error);
  if (notice?.unexpected) {
    console.error(error);
  }
  return notice;
}

/** Con él se encuentra la petición en los logs. Los errores que no vienen de un servicio no lo tienen. */
export function supportCode(correlationId: string | undefined): HTMLElement | null {
  return correlationId ? h('small', {}, `Código para soporte: ${correlationId}`) : null;
}

export class Notifier {
  readonly element = h('div', { class: 'notices', role: 'status', 'aria-live': 'polite', 'aria-atomic': 'false' });
  /** Se cierra el último aviso con el foco dentro: adónde llevarlo lo sabe el marco, no los avisos. */
  onFocusLost: () => void = () => undefined;
  /** Cómo cerrar cada aviso visible, del más nuevo al más antiguo. */
  private closers: Array<() => void> = [];

  constructor(private readonly scheduler: Scheduler) {}

  ok(message: string): void {
    this.show(message, 'ok');
  }

  /** Las cancelaciones y los 401 que cierran la sesión no se enseñan aquí. */
  error(error: unknown): void {
    const notice = explain(error);
    if (notice) {
      this.show(notice.message, 'error', notice.correlationId);
    }
  }

  /** Ejecuta la tarea y enseña su error, si lo hay. */
  async guard(task: () => Promise<void>): Promise<void> {
    try {
      await task();
    } catch (error) {
      this.error(error);
    }
  }

  clear(): void {
    this.closers.forEach((close) => close());
  }

  private show(message: string, kind: NoticeKind, correlationId?: string): void {
    let cancelTimer: Cancel = () => undefined;
    const close = () => {
      cancelTimer();
      this.remove(notice);
      this.closers = this.closers.filter((other) => other !== close);
    };
    const notice = h(
      'div',
      { class: `notice notice-${kind}` },
      h('span', {}, message),
      supportCode(correlationId),
      h('button', { type: 'button', class: 'link', 'aria-label': 'Cerrar aviso', onclick: close }, '×'),
    );
    this.element.prepend(notice);
    // Los avisos se desplazan aparte: quien hubiera bajado por ellos no vería el nuevo.
    this.element.scrollTop = 0;
    if (kind === 'ok') {
      cancelTimer = this.scheduler.after(OK_VISIBLE_MS, close);
    }
    this.closers = [close, ...this.closers];
    this.closers.slice(MAX_VISIBLE).forEach((closeOldest) => closeOldest());
  }

  /** Si el foco estaba en el aviso, pasa al siguiente (o al anterior si era el último): al quitarlo se perdería. */
  private remove(notice: HTMLElement): void {
    const hadFocus = notice.contains(document.activeElement);
    const neighbour = notice.nextElementSibling ?? notice.previousElementSibling;
    notice.remove();
    if (!hadFocus) {
      return;
    }
    if (neighbour) {
      neighbour.querySelector('button')?.focus();
    } else {
      this.onFocusLost();
    }
  }
}
