/** Da una Idempotency-Key a cada operación y la reutiliza si se repite tras un fallo de red, para no hacerla dos veces. */
import { ApiError } from './apiError';

export class IdempotentActions {
  private readonly pending = new Map<string, string>();

  constructor(private readonly newKey: () => string) {}

  async run<T>(operation: string, call: (idempotencyKey: string) => Promise<T>): Promise<T> {
    const key = this.pending.get(operation) ?? this.newKey();
    this.pending.set(operation, key);
    try {
      const result = await call(key);
      this.pending.delete(operation);
      return result;
    } catch (error) {
      if (!(error instanceof ApiError) || !error.isTransient()) {
        this.pending.delete(operation);
      }
      throw error;
    }
  }

  isPending(operation: string): boolean {
    return this.pending.has(operation);
  }
}
