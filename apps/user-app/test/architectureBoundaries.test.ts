/** Fronteras de la arquitectura: qué puede importar y usar cada capa. Equivale a ArchitectureBoundariesTest en Java. */
import { readdirSync, readFileSync } from 'node:fs';
import { dirname, join, posix, relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

const SOURCE_ROOT = join(dirname(fileURLToPath(import.meta.url)), '..', 'src');

/** Carpetas que puede importar cada capa. composition une todas y solo main.ts la importa a ella. */
const ALLOWED_LAYERS: Record<string, readonly string[]> = {
  domain: ['domain'],
  application: ['application', 'domain'],
  infrastructure: ['infrastructure', 'application', 'domain'],
  interfaces: ['interfaces', 'application', 'domain'],
  composition: ['composition', 'interfaces', 'infrastructure', 'application', 'domain'],
  'main.ts': ['composition', 'interfaces', 'styles.css'],
};

const CORE_LAYERS = ['domain', 'application'];

/** Lo que el núcleo solo puede obtener a través de un puerto. */
const FORBIDDEN_IN_CORE = [
  /\bfetch\b/,
  /\bdocument\b/,
  /\bwindow\b/,
  /\bglobalThis\b/,
  /\bnavigator\b/,
  /\b(session|local)Storage\b/,
  /\bset(Timeout|Interval)\b/,
  /\bDate\.now\b/,
  /\bnew Date\b(?!\s*\(\s*[^\s)])/,
  /\bMath\.random\b/,
  /\bcrypto\b/,
  /\bXMLHttpRequest\b/,
  /\bconsole\b/,
  // `location` y `performance` también son nombres del dominio: se reconocen las del navegador por sus miembros.
  /(?<![\w.$])location\.(hash|href|host|hostname|origin|pathname|port|protocol|search|assign|reload|replace)\b/,
  /(?<![\w.$])performance\.(now|timeOrigin|timing|mark|measure|getEntries\w*)\b/,
  /(?<![\w.$])self\s*[.[]/,
  /\bAbortSignal\.timeout\b/,
  /\b(indexedDB|WebSocket|EventSource|requestAnimationFrame)\b/,
];

const FORBIDDEN_EVERYWHERE = [
  /\b(inner|outer)HTML\b/,
  /\binsertAdjacentHTML\b/,
  /\bsetHTMLUnsafe\b/,
  /\b(DOMParser|createContextualFragment)\b/,
  /\b(eval|Function)\s*\(/,
  /setAttribute\(\s*['"`]on/i,
  /\bdocument\.write\b/,
  /javascript:/i,
  // Darle un valor, por propiedad o por atributo; la lista de atributos prohibidos de dom.ts solo lo nombra.
  /\.srcdoc\b|\bsrcdoc['"]?\s*:|setAttribute\(\s*['"]srcdoc['"]/i,
];

interface SourceFile {
  /** Ruta desde src, siempre con `/`. */
  path: string;
  text: string;
}

function sourceFiles(): SourceFile[] {
  return readdirSync(SOURCE_ROOT, { recursive: true, withFileTypes: true })
    .filter((entry) => entry.isFile() && entry.name.endsWith('.ts'))
    .map((entry) => join(entry.parentPath, entry.name))
    .map((file) => ({ path: relative(SOURCE_ROOT, file).split(sep).join('/'), text: readFileSync(file, 'utf8') }));
}

function layerOf(path: string): string {
  return path.split('/')[0];
}

/** Módulos importados (también con export, import() o solo por su efecto), resueltos desde src. */
function importsOf({ path, text }: SourceFile): string[] {
  const modules = [...text.matchAll(/(?:\bfrom|\bimport)\s*\(?\s*['"]([^'"]+)['"]/g)].map((match) => match[1]);
  return modules.map((module) => (module.startsWith('.') ? posix.join(posix.dirname(path), module) : `package:${module}`));
}

function withoutComments(text: string): string {
  return text.replace(/\/\*[\s\S]*?\*\//g, '').replace(/(^|\s)\/\/.*$/gm, '');
}

function forbiddenImports(file: SourceFile): string[] {
  const allowed = ALLOWED_LAYERS[layerOf(file.path)] ?? [];
  return importsOf(file)
    .filter((module) => !allowed.includes(layerOf(module)))
    .map((module) => `${file.path} -> ${module}`);
}

/** Las pantallas de una feature (carpetas de interfaces/ui) se enlazan por su ruta, no se importan. */
function importsBetweenFeatures(file: SourceFile): string[] {
  const featureOf = (path: string) => /^interfaces\/ui\/([^/]+)\/./.exec(path)?.[1];
  const own = featureOf(file.path);
  return importsOf(file)
    .filter((module) => file.path.startsWith('interfaces/') && featureOf(module) !== undefined && featureOf(module) !== own)
    .map((module) => `${file.path} -> ${module}`);
}

function forbiddenUses(file: SourceFile): string[] {
  const rules = [...FORBIDDEN_EVERYWHERE, ...(CORE_LAYERS.includes(layerOf(file.path)) ? FORBIDDEN_IN_CORE : [])];
  const code = withoutComments(file.text);
  return rules.filter((rule) => rule.test(code)).map((rule) => `${file.path} uses ${rule.source}`);
}

describe('architecture boundaries', () => {
  const files = sourceFiles();

  it('finds the source code of every layer', () => {
    expect(new Set(files.map((file) => layerOf(file.path)))).toEqual(new Set(Object.keys(ALLOWED_LAYERS)));
  });

  it('each layer imports only what it is allowed to', () => {
    expect(files.flatMap(forbiddenImports)).toEqual([]);
  });

  it('the screens of a feature do not import those of another one', () => {
    expect(files.flatMap(importsBetweenFeatures)).toEqual([]);
  });

  it('domain and application reach the outside only through ports, and nobody writes HTML', () => {
    expect(files.flatMap(forbiddenUses)).toEqual([]);
  });
});

describe('the boundary rules themselves', () => {
  it.each([
    ['domain/a.ts', "import type { X } from '../application/ports/tripPorts';"],
    ['application/a.ts', "import { HttpClient } from '../infrastructure/httpClient';"],
    ['application/ports/a.ts', "export * from '../../interfaces/ui/dom';"],
    ['interfaces/ui/a.ts', "const http = await import('../../infrastructure/httpClient');"],
    ['infrastructure/a.ts', "import {\n  h,\n} from '../interfaces/ui/dom';"],
    ['interfaces/ui/a.ts', "import '../../composition/core';"],
    ['domain/a.ts', "import { parse } from 'yaml';"],
  ])('detect the forbidden import of %s: %s', (path, text) => {
    expect(forbiddenImports({ path, text })).toHaveLength(1);
  });

  it('detect a screen that imports another feature, but not its own or the common pieces', () => {
    const imports = (module: string) => importsBetweenFeatures({ path: 'interfaces/ui/trip/view.ts', text: `import { x } from '${module}';` });

    expect(imports('../account/profileView')).toHaveLength(1);
    expect([...imports('./labels'), ...imports('../dom')]).toEqual([]);
  });

  it.each([
    'await fetch(url)',
    'document.title',
    'window.location',
    'localStorage.getItem(key)',
    'setTimeout(task, 5)',
    'const now = Date.now()',
    'new Date()',
    'Math.random()',
    'crypto.randomUUID()',
    'new XMLHttpRequest()',
    'console.error(error)',
    'location.hash',
    'const now = new Date;',
    'performance.now()',
    'AbortSignal.timeout(3000)',
    'indexedDB.open(name)',
    'new WebSocket(url)',
    'new EventSource(url)',
    'requestAnimationFrame(paint)',
    'self.origin',
  ])('detect in the core: %s', (text) => {
    expect(forbiddenUses({ path: 'application/a.ts', text })).toHaveLength(1);
    expect(forbiddenUses({ path: 'infrastructure/a.ts', text })).toEqual([]);
  });

  it.each([
    'element.innerHTML = name;',
    'element.setHTMLUnsafe(name)',
    "h('iframe', { srcdoc: page })",
    "h('iframe', { 'srcdoc': page })",
    'frame.srcdoc = page',
    "frame.setAttribute('srcdoc', page)",
    "h('a', { href: 'javascript:void 0' })",
    'eval(code)',
    'new Function(code)',
    'new DOMParser()',
    'range.createContextualFragment(html)',
    "button.setAttribute('onclick', code)",
  ])('detect in any layer: %s', (text) => {
    expect(forbiddenUses({ path: 'interfaces/ui/a.ts', text })).toHaveLength(1);
  });

  it.each([
    '/** Sin fetch ni innerHTML. */\nconst a = new Date(b); // window',
    'interface Report { location?: Location }',
    'const lat = report.location.lat; const { location } = report; use(location.lat);',
    'const location = report.location;',
    'let location;\nlocation = report.location;',
    'const { performance } = vehicle; use(performance.score, itself.id);',
    'function f(signal: AbortSignal, at: Date) { return new Date(at); }',
    'const range = new DateRange;',
    "retrieval(id); isFunction(id); element.setAttribute('open', '');",
    'if (report.location === null) return;',
  ])('do not mistake for a forbidden use: %s', (text) => {
    expect(forbiddenUses({ path: 'domain/a.ts', text })).toEqual([]);
  });

  it('let the dom name the attributes it refuses', () => {
    const text = "interface Props { srcdoc?: never }\nconst FORBIDDEN = ['style', 'srcdoc'];";

    expect(forbiddenUses({ path: 'interfaces/ui/dom.ts', text })).toEqual([]);
  });
});
