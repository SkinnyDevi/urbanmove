/** Error de un servicio en formato RFC 7807, o fallo de red (status 0), con el correlationId para buscarlo en los logs. */
export interface FieldError {
  field: string;
  message: string;
}

export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly type: string,
    readonly title: string,
    readonly detail: string | undefined,
    readonly correlationId: string,
    readonly errors: FieldError[] = [],
    readonly extra: Record<string, unknown> = {},
  ) {
    super(detail ?? title);
  }

  static network(correlationId: string, cause: string): ApiError {
    return new ApiError(0, '/problems/network', 'Sin conexión con el servicio', cause, correlationId);
  }

  isTransient(): boolean {
    return this.status === 0 || this.status === 408 || this.status === 429 || this.status >= 500;
  }

  isUnauthorized(): boolean {
    return this.status === 401;
  }

  userMessage(): string {
    if (this.status === 0) {
      return 'No hay conexión con el servicio. Vuelve a intentarlo.';
    }
    if (this.errors.length > 0) {
      return this.errors.map((e) => `${e.field}: ${e.message}`).join(' · ');
    }
    return this.detail ?? this.title;
  }
}
