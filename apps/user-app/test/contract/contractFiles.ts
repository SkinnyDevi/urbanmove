/** Lee los contratos de docs/contracts, sigue sus $ref entre ficheros y valida datos contra un punto de ellos. */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { Ajv2020, type ValidateFunction } from 'ajv/dist/2020';
import addFormats from 'ajv-formats';
import { parse } from 'yaml';

const CONTRACTS_ROOT = join(dirname(fileURLToPath(import.meta.url)), '../../../../docs/contracts');
/** Base ficticia: así los $ref relativos entre ficheros se resuelven como URL normales. */
const BASE = 'https://contracts.invalid/';

export type Json = Record<string, unknown>;

/** Nodo de un contrato y dónde está, para poder resolver sus $ref relativos. */
export interface Located {
  file: string;
  pointer: string;
  value: Json;
}

export class ContractFiles {
  private readonly documents = new Map<string, Json>();
  private readonly validators = new Map<string, ValidateFunction>();
  private readonly ajv = new Ajv2020({ strict: false, allErrors: true });

  constructor(private readonly root: string = CONTRACTS_ROOT) {
    addFormats(this.ajv);
  }

  /** Carga el fichero (y los que referencia) la primera vez que se pide. */
  load(file: string): Json {
    const loaded = this.documents.get(file);
    if (loaded) {
      return loaded;
    }
    const path = join(this.root, file);
    if (!existsSync(path)) {
      throw new Error(`Contract file not found: ${path}. Contract tests need the whole repository, with docs/contracts.`);
    }
    const document = parse(readFileSync(path, 'utf8')) as Json;
    this.documents.set(file, document);
    this.ajv.addSchema(document, BASE + file);
    referencesIn(document).forEach((reference) => this.load(resolve(file, reference).file));
    return document;
  }

  /** Nodo hijo, siguiendo los $ref que haya; undefined si no existe. */
  child(parent: Located, ...keys: string[]): Located | undefined {
    let node: Located | undefined = parent;
    for (const key of keys) {
      const value: unknown = node?.value[key];
      node = node && isObject(value) ? this.follow({ file: node.file, pointer: `${node.pointer}/${escape(key)}`, value }) : undefined;
    }
    return node;
  }

  /** Errores de los datos contra el esquema de ese nodo; también falla cualquier propiedad que el esquema no declare. */
  errors(schema: Located, data: unknown): string[] {
    const reference = `${BASE}${schema.file}#${schema.pointer}`;
    const validate = this.validators.get(reference) ?? this.ajv.compile({ $ref: reference, unevaluatedProperties: false });
    this.validators.set(reference, validate);
    validate(data);
    return (validate.errors ?? []).map(
      ({ instancePath, message, params }) => `${instancePath || '(root)'} ${message} ${JSON.stringify(params)}`,
    );
  }

  private follow(node: Located): Located {
    if (typeof node.value.$ref !== 'string') {
      return node;
    }
    const { file, pointer } = resolve(node.file, node.value.$ref);
    const keys = pointer.split('/').slice(1).map(unescape);
    const value = keys.reduce<unknown>((parent, key) => (isObject(parent) ? parent[key] : undefined), this.load(file));
    if (!isObject(value)) {
      throw new Error(`Broken $ref ${node.value.$ref} in ${node.file}`);
    }
    return this.follow({ file, pointer, value });
  }
}

export function isObject(value: unknown): value is Json {
  return typeof value === 'object' && value !== null;
}

function resolve(file: string, reference: string): { file: string; pointer: string } {
  const url = new URL(reference, BASE + file);
  return { file: url.pathname.slice(1), pointer: url.hash.slice(1) };
}

function referencesIn(node: unknown): string[] {
  if (!isObject(node)) {
    return [];
  }
  const own = typeof node.$ref === 'string' && !node.$ref.startsWith('#') ? [node.$ref] : [];
  return [...own, ...Object.values(node).flatMap(referencesIn)];
}

/** JSON Pointer dentro de una URL: `/rides/{rideId}` se escribe `~1rides~1%7BrideId%7D`. */
function escape(key: string): string {
  return encodeURIComponent(key.replace(/~/g, '~0').replace(/\//g, '~1'));
}

function unescape(key: string): string {
  return decodeURIComponent(key).replace(/~1/g, '/').replace(/~0/g, '~');
}
