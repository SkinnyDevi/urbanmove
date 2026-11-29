/** Guarda el token en sessionStorage: se borra al cerrar la pestaña y la app funciona aunque el navegador lo bloquee. */
const KEY = 'urbanmove.maintenance.token';

export class SessionStore {
  constructor(private readonly storage: () => Storage | null = () => globalThis.sessionStorage ?? null) {}

  load(): string | null {
    try {
      return this.storage()?.getItem(KEY) ?? null;
    } catch {
      return null;
    }
  }

  save(token: string): void {
    try {
      this.storage()?.setItem(KEY, token);
    } catch {
      return;
    }
  }

  clear(): void {
    try {
      this.storage()?.removeItem(KEY);
    } catch {
      return;
    }
  }
}
