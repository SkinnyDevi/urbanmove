/** Sesión abierta en la app: abrirla con el token del login, recuperarla al recargar, vigilar su caducidad y cerrarla. */
import { InvalidSessionError, isExpired, sessionFromToken, type Session } from '../domain/session';
import type { Cancel, Clock, Scheduler, TokenStore } from './ports/devicePorts';

export type SessionEnd =
  | 'logout'
  | 'expired'
  /** Un servicio ha respondido 401. */
  | 'rejected'
  /** El navegador ha recuperado la página de su memoria: después se ha podido salir en otra, y esta no lo sabría. */
  | 'page-restored'
  | 'account-closed';

export type SessionChange = { kind: 'opened'; session: Session } | { kind: 'closed'; reason: SessionEnd };

export interface SessionDependencies {
  tokens: TokenStore;
  clock: Clock;
  scheduler: Scheduler;
}

/** Se vuelve a mirar cada poco: la hora estimada se corrige sobre la marcha y un móvil suspendido retrasa las esperas. */
const EXPIRY_CHECK_MS = 30_000;

export class SessionManager {
  private session: Session | null = null;
  private cancelExpiryCheck: Cancel = () => undefined;
  private readonly listeners = new Set<(change: SessionChange) => void>();

  constructor(private readonly deps: SessionDependencies) {}

  current(): Session | null {
    return this.session;
  }

  token(): string | null {
    return this.session?.token ?? null;
  }

  subscribe(listener: (change: SessionChange) => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  /** Tras el login. Lanza InvalidSessionError si el token no sirve para esta app. */
  open(token: string): Session {
    const session = sessionFromToken(token);
    if (this.hasExpired(session)) {
      throw new InvalidSessionError('La sesión ha caducado. Vuelve a entrar.');
    }
    this.deps.tokens.save(token);
    this.begin(session);
    return session;
  }

  /** Al arrancar: recupera la sesión guardada en la pestaña, si la hay y se entiende. */
  restore(): Session | null {
    const token = this.deps.tokens.load();
    if (token === null) {
      return null;
    }
    try {
      return this.open(token);
    } catch (error) {
      if (!(error instanceof InvalidSessionError)) {
        throw error;
      }
      this.deps.tokens.clear();
      return null;
    }
  }

  close(reason: SessionEnd): void {
    if (this.session === null) {
      return;
    }
    this.cancelExpiryCheck();
    this.session = null;
    this.deps.tokens.clear();
    this.notify({ kind: 'closed', reason });
  }

  /** Un servicio ha rechazado este token: cierra la sesión, o devuelve false si el token es de una sesión anterior. */
  reject(token: string): boolean {
    if (token !== this.token()) {
      return false;
    }
    this.close('rejected');
    return true;
  }

  private begin(session: Session): void {
    this.cancelExpiryCheck();
    this.session = session;
    this.watchExpiry(session);
    this.notify({ kind: 'opened', session });
  }

  private watchExpiry(session: Session): void {
    if (session.expiresAt === null) {
      return;
    }
    if (this.hasExpired(session)) {
      this.close('expired');
      return;
    }
    const left = session.expiresAt.getTime() - this.deps.clock.now().getTime();
    const pause = left > 0 ? Math.min(left, EXPIRY_CHECK_MS) : EXPIRY_CHECK_MS;
    this.cancelExpiryCheck = this.deps.scheduler.after(pause, () => this.watchExpiry(session));
  }

  /** Sin hora del servidor no se expulsa a nadie: el reloj del móvil puede estar mal y un 401 ya cerraría la sesión. */
  private hasExpired(session: Session): boolean {
    return this.deps.clock.isSynchronized() && isExpired(session, this.deps.clock.now());
  }

  private notify(change: SessionChange): void {
    this.listeners.forEach((listener) => listener(change));
  }
}
