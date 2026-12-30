/** Reglas de texto comunes a los formularios: cuentan caracteres como los servicios (puntos de código, no UTF-16). */
export interface TextLimits {
  min: number;
  max: number;
}

/** Motivo por el que el texto no vale, en español, o null si es válido. */
export function textProblem(text: string, { min, max }: TextLimits): string | null {
  const length = [...text].length;
  if (min > 0 && text.trim().length === 0) {
    return 'Este dato es obligatorio';
  }
  if (length < min) {
    return `Debe tener al menos ${min} caracteres`;
  }
  return length > max ? `Debe tener como máximo ${max} caracteres` : null;
}
