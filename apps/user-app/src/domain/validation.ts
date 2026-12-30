/** Reglas de texto comunes a los formularios: cuentan caracteres como los servicios (puntos de código, no UTF-16). */
export interface TextLimits {
  min: number;
  max: number;
}

/** Motivo por el que el texto no vale, en español, o null si es válido. Los espacios solos cuentan como vacío. */
export function textProblem(text: string, limits: TextLimits): string | null {
  return lengthProblem(limits.min > 0 && text.trim() === '' ? '' : text, limits);
}

/** Como textProblem, pero cada espacio cuenta: para lo que el servicio usa sin recortar. */
export function lengthProblem(text: string, { min, max }: TextLimits): string | null {
  const length = [...text].length;
  if (min > 0 && length === 0) {
    return 'Este dato es obligatorio';
  }
  if (length < min) {
    return `Debe tener al menos ${min} caracteres`;
  }
  return length > max ? `Debe tener como máximo ${max} caracteres` : null;
}
