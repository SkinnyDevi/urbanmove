/** Problemas RFC 7807 de una respuesta: el contrato tiene que declarar su `type`, y si le da un esquema propio, es ese el que vale. */
import { isObject, type ContractFiles, type Located } from './contractFiles';

/** Las respuestas genéricas de common.yaml (BadRequest, Unauthorized, Forbidden y NotFound) no escriben su `type`. */
const GENERIC_TYPES: Record<number, string> = {
  400: '/problems/validation',
  401: '/problems/unauthorized',
  403: '/problems/forbidden',
  404: '/problems/not-found',
};

export interface ProblemResponse {
  response: Located;
  schema: Located;
  status: number;
  body: unknown;
}

export function problemErrors(files: ContractFiles, { response, schema, status, body }: ProblemResponse): string[] {
  if (!isObject(body)) {
    return files.errors(schema, body);
  }
  const alternatives = alternativesOf(files, schema);
  const declared = declaredTypes(files, response, alternatives);
  const types = declared.size > 0 ? declared : new Set([GENERIC_TYPES[status]]);
  // Dentro de un anyOf, el Problem genérico daría por bueno uno al que le faltan los datos de su tipo.
  const own = alternatives.find((alternative) => ownType(files, alternative) === body.type);
  return [
    ...(body.status === status ? [] : [`body.status is ${body.status}`]),
    ...(types.has(String(body.type)) ? [] : [`the contract does not declare ${body.type}, only ${[...types].join(', ')}`]),
    ...files.errors(own ?? schema, body),
  ];
}

function alternativesOf(files: ContractFiles, schema: Located): Located[] {
  const list = files.child(schema, 'anyOf');
  return list ? Object.keys(list.value).flatMap((index) => files.child(list, index) ?? []) : [schema];
}

/** El `type` que fija el esquema con `const`, si fija alguno. */
function ownType(files: ContractFiles, schema: Located): string | undefined {
  const parts = files.child(schema, 'allOf');
  const constants = Object.keys(parts?.value ?? {}).map((index) => files.child(parts!, index, 'properties', 'type')?.value.const);
  return constants.find((constant) => typeof constant === 'string');
}

/** Los tipos que nombra la respuesta: en su descripción, en sus ejemplos y en los esquemas propios de cada tipo. */
function declaredTypes(files: ContractFiles, response: Located, alternatives: Located[]): Set<string> {
  const media = files.child(response, 'content', 'application/problem+json')?.value ?? {};
  const written = JSON.stringify([response.value.description, media.example, media.examples]).match(/\/problems\/[a-z-]+/g) ?? [];
  return new Set([...written, ...alternatives.flatMap((alternative) => ownType(files, alternative) ?? [])]);
}
