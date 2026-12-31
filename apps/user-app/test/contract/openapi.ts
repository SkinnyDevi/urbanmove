/**
 * Arnés de contrato: comprueba lo que un adaptador envía de verdad y las respuestas de prueba contra docs/contracts/openapi.
 * Con `expectRequest(call, 'startRide')` y `expectResponse('rides', 'startRide', 201, body)` basta para cubrir una operación.
 */
import { headersOf, type Call } from '../doubles';
import { ContractFiles, isObject, type Json, type Located } from './contractFiles';
import { problemErrors } from './problems';

const files = new ContractFiles();
const METHODS = ['get', 'post', 'put', 'patch', 'delete'];

interface Operation {
  id: string;
  method: string;
  /** Plantilla del contrato, p. ej. `/rides/{rideId}/finish`. */
  path: string;
  node: Located;
  isPublic: boolean;
}

interface Parameter {
  name: string;
  in: string;
  required: boolean;
  schema: Located;
}

/** Falla si la petición no es la operación indicada o no cumple su contrato: ruta, consulta, cabeceras o cuerpo. */
export function expectRequest(call: Call, operationId: string): void {
  const url = new URL(call.url, 'http://app.invalid');
  const [, service, path] = /^\/api\/([^/]+)(\/.*)$/.exec(url.pathname) ?? [];
  if (!service) {
    throw new Error(`${call.url} is not under /api/<service>/`);
  }
  const operation = operationsOf(service).find(({ id }) => id === operationId);
  if (!operation) {
    throw new Error(`${service}.yaml has no operation ${operationId}`);
  }
  const pathValues = matchPath(operation.path, path);
  if (!pathValues || operation.method !== call.init.method?.toLowerCase()) {
    throw new Error(`${call.init.method} ${path} is not ${operationId} (${operation.method} ${operation.path})`);
  }
  const parameters = parametersOf(operation);
  fail(`Request ${operationId}`, [
    ...parameterErrors(parameters, 'path', pathValues),
    ...queryErrors(parameters, url.searchParams),
    ...headerErrors(operation, parameters, call),
    ...requestBodyErrors(operation, call.init.body),
  ]);
}

/** Falla si el contrato no contempla ese código para la operación o el cuerpo no cumple su esquema. */
export function expectResponse(service: string, operationId: string, status: number, body?: unknown): void {
  const operation = operationsOf(service).find(({ id }) => id === operationId);
  const response = operation && files.child(operation.node, 'responses', String(status));
  if (!response) {
    throw new Error(`${service}.yaml has no response ${status} for ${operationId}`);
  }
  const schema = schemaOf(response);
  const what = `Response ${operationId} ${status}`;
  if (!schema) {
    fail(what, body === undefined ? [] : ['the contract declares no body']);
    return;
  }
  fail(what, status >= 400 ? problemErrors(files, { response, schema, status, body }) : files.errors(schema, body));
}

function operationsOf(service: string): Operation[] {
  const file = `openapi/${service}.yaml`;
  const document: Located = { file, pointer: '', value: files.load(file) };
  const paths = files.child(document, 'paths')!;
  return Object.keys(paths.value).flatMap((path) =>
    METHODS.flatMap((method) => {
      const node = files.child(paths, path, method);
      const security = node?.value.security ?? document.value.security;
      const isPublic = !Array.isArray(security) || security.length === 0;
      return node ? [{ id: String(node.value.operationId), method, path, node, isPublic }] : [];
    }),
  );
}

function matchPath(template: string, path: string): Record<string, string> | null {
  const names = [...template.matchAll(/\{([^}]+)\}/g)].map((match) => match[1]);
  const values = new RegExp(`^${template.replace(/\{[^}]+\}/g, '([^/]+)')}$`).exec(path)?.slice(1);
  return values ? Object.fromEntries(names.map((name, index) => [name, decodeURIComponent(values[index])])) : null;
}

function parametersOf(operation: Operation): Parameter[] {
  const list = files.child(operation.node, 'parameters');
  return Object.keys(list?.value ?? {}).map((index) => {
    const node = files.child(list!, index)!;
    const { name, in: place, required } = node.value;
    return { name: String(name), in: String(place), required: required === true, schema: files.child(node, 'schema')! };
  });
}

function parameterErrors(parameters: Parameter[], place: string, values: Record<string, string>): string[] {
  const declared = parameters.filter((parameter) => parameter.in === place);
  const unknown = Object.keys(values).filter((name) => !declared.some((parameter) => parameter.name === name));
  return [
    ...unknown.map((name) => `unknown ${place} parameter ${name}`),
    ...declared.flatMap(({ name, required, schema }) => {
      if (values[name] === undefined) {
        return required ? [`missing ${place} parameter ${name}`] : [];
      }
      return files.errors(schema, typed(values[name], schema.value)).map((error) => `${place} parameter ${name}: ${error}`);
    }),
  ];
}

/** El cliente no envía parámetros vacíos ni repetidos: cada servicio los entendería a su manera. */
function queryErrors(parameters: Parameter[], params: URLSearchParams): string[] {
  const names = [...params.keys()];
  const repeated = new Set(names.filter((name, index) => names.indexOf(name) !== index));
  const empty = [...params].filter(([, value]) => value === '');
  return [
    ...[...repeated].map((name) => `repeated query parameter ${name}`),
    ...empty.map(([name]) => `empty query parameter ${name}`),
    ...parameterErrors(parameters, 'query', Object.fromEntries(params)),
  ];
}

/** Las listas viajan separadas por comas (`style: form`, `explode: false`) y los números, como texto. */
function typed(text: string, schema: Json): unknown {
  if (schema.type === 'array') {
    return text.split(',');
  }
  return schema.type === 'integer' || schema.type === 'number' ? Number(text) : text;
}

function headerErrors(operation: Operation, parameters: Parameter[], call: Call): string[] {
  const { Accept, Authorization, 'Content-Type': contentType, ...others } = headersOf(call);
  const signed = /^Bearer (?!(undefined|null)$)\S+$/.test(Authorization ?? '');
  const expectedType = call.init.body ? 'application/json' : undefined;
  return [
    ...(Accept === 'application/json' ? [] : [`Accept is ${Accept}`]),
    ...(contentType === expectedType ? [] : [`Content-Type is ${contentType}`]),
    ...(signed === operation.isPublic ? [`Authorization ${signed ? 'sent to a public operation' : 'is missing'}`] : []),
    // El contrato lo deja opcional, pero AGENTS.md 6 obliga a propagarlo siempre.
    ...(others['X-Correlation-Id'] ? [] : ['missing header parameter X-Correlation-Id']),
    ...parameterErrors(parameters, 'header', others),
  ];
}

function requestBodyErrors(operation: Operation, body: BodyInit | null | undefined): string[] {
  const declared = files.child(operation.node, 'requestBody');
  if (body === undefined || body === null) {
    return declared?.value.required === true ? ['the body is missing'] : [];
  }
  const schema = declared && schemaOf(declared);
  return schema ? files.errors(schema, JSON.parse(String(body))).map((error) => `body: ${error}`) : ['the contract declares no body'];
}

function schemaOf(node: Located): Located | undefined {
  const content = files.child(node, 'content');
  const mediaType = Object.keys(content?.value ?? {}).find((type) => isObject(content?.value[type]));
  return content && mediaType ? files.child(content, mediaType, 'schema') : undefined;
}

function fail(what: string, errors: string[]): void {
  if (errors.length > 0) {
    throw new Error(`${what} does not follow the contract:\n- ${errors.join('\n- ')}`);
  }
}
