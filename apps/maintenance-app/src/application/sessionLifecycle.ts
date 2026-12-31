/** Ciclo de la sesión del técnico: restaurarla al cargar, abrirla, y cerrarla al salir o al caducar. */
import { InvalidSessionError, isExpired, sessionFromToken, type Session } from '../domain/session';
import type { Timer, TokenStore } from './ports';

/** Lo máximo que admite setTimeout: con una espera mayor, la tarea se ejecutaría al momento. */
const MAX_TIMER_MS = 2_147_483_647;
const SESSION_EXPIRED = 'La sesión ha caducado. Vuelve a entrar.';

export interface SessionScreens {
  showApp(session: Session): void;
  showLogin(message?: string): void;
}

export interface SessionLifecycleDependencies {
  store: TokenStore;
  timer: Timer;
  now: () => Date;
  screens: SessionScreens;
}

export class SessionLifecycle {
  private current: Session | null = null;
  private cancelExpiry: () => void = () => undefined;

  constructor(private readonly deps: SessionLifecycleDependencies) {}

  restore(): void {
    const saved = this.deps.store.load();
    if (!saved) {
      this.end();
      return;
    }
    let session: Session;
    try {
      session = sessionFromToken(saved, this.deps.now());
    } catch (error) {
      this.end(error instanceof InvalidSessionError && error.reason === 'expired' ? SESSION_EXPIRED : undefined);
      return;
    }
    this.open(session);
  }

  open(session: Session): void {
    this.cancelExpiry();
    this.current = session;
    this.deps.store.save(session.token);
    this.cancelExpiry = this.scheduleExpiry(session);
    this.deps.screens.showApp(session);
  }

  /** Se compara el objeto y no el token: dos entradas en el mismo segundo reciben un JWT idéntico. */
  expire(session: Session): void {
    if (session === this.current) {
      this.end(SESSION_EXPIRED);
    }
  }

  close(): void {
    this.end();
  }

  private end(message?: string): void {
    this.cancelExpiry();
    this.current = null;
    this.deps.store.clear();
    this.deps.screens.showLogin(message);
  }

  private scheduleExpiry(session: Session): () => void {
    const now = this.deps.now();
    const remaining = session.expiresAt ? session.expiresAt.getTime() - now.getTime() : Infinity;
    if (isExpired(session, now) || remaining >= MAX_TIMER_MS) {
      return () => undefined;
    }
    return this.deps.timer.schedule(() => this.expire(session), remaining);
  }
}
