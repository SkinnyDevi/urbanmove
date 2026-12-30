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

export class Notifier {
  readonly element = h('div', { class: 'notices', role: 'status', 'aria-live': 'polite', 'aria-atomic': 'false' });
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
      notice.remove();
      this.closers = this.closers.filter((other) => other !== close);
    };
    const notice = h(
      'div',
      { class: `notice notice-${kind}` },
      h('span', {}, message),
      correlationId ? h('small', {}, `Código para soporte: ${correlationId}`) : null,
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
}
