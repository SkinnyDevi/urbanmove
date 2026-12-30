/** Avisos en pantalla; los errores muestran el correlationId para buscar la petición en los logs de los servicios. */
import { errorNotice, type ErrorNotice } from '../../application/apiError';
import type { Scheduler } from '../../application/ports/devicePorts';
import { h } from './dom';

type NoticeKind = 'ok' | 'error';

const VISIBLE_MS: Record<NoticeKind, number> = { ok: 5000, error: 15_000 };

/** Qué enseñar de un error, o null si nada; uno inesperado es un fallo de programación y se deja en la consola. */
export function explain(error: unknown): ErrorNotice | null {
  const notice = errorNotice(error);
  if (notice?.unexpected) {
    console.error(error);
  }
  return notice;
}

export class Notifier {
  readonly element = h('div', { class: 'notices', role: 'status', 'aria-live': 'polite' });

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

  private show(message: string, kind: NoticeKind, correlationId?: string): void {
    const close = () => {
      cancelTimer();
      notice.remove();
    };
    const notice = h(
      'div',
      { class: `notice notice-${kind}` },
      h('span', {}, message),
      correlationId ? h('small', {}, `Código para soporte: ${correlationId}`) : null,
      h('button', { type: 'button', class: 'link', 'aria-label': 'Cerrar aviso', onclick: close }, '×'),
    );
    this.element.prepend(notice);
    const cancelTimer = this.scheduler.after(VISIBLE_MS[kind], () => notice.remove());
  }
}
