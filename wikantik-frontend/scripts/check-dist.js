// Post-build guard, run by `npm run build` (and so by the WAR build) after `vite build`:
//   1. dist/index.html must not modulepreload any chunk holding diagram-library code. Mermaid (~1.2 MB gzip
//      in all) is loaded only by the rendered-fence pass, for a page that has a diagram; a preload would make
//      every page download it. Checked three ways: chunk file name, chunk content, and — via the module map the
//      build's chunk-modules plugin records (vite.config.js) — whether the chunk holds any MERMAID_FAMILY module.
//      Mermaid's minified chunks mostly never spell "mermaid", so the module map is the check that matters.
//   2. No chunk may exceed the 700 kB budget unless it is a known monolithic lazy library (see the
//      chunkSizeWarningLimit comment in vite.config.js) — so raising Vite's warning limit for those never hides
//      unexpected bloat elsewhere.
//   3. No style sheet or font comes from another host (SDS-32), and a style sheet names its files relative to itself,
//      so that they are found when the wiki runs under a context path.
//   4. The design system stays switched off in what is built: every selector of a sheet that holds it asks for the
//      mark on <html> (scripts/toolScope.js), index.html loads such a sheet only through the link that is disabled, and
//      it has the three places the server changes to switch the system on (scripts/designShell.js).
// Usage: node scripts/check-dist.js [distDir [chunkModulesJson]]   (defaults: dist, the build's module map).
// Exit 1 with one line per problem.
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { basename, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { CHUNK_MODULES_FILE, MERMAID_FAMILY, UNDER } from './bundleFamilies.js';
import { ICON, SHELL_PLACES, SWITCH } from './designShell.js';
import { SCOPE } from './toolScope.js';

/** Code from these libraries must never be modulepreloaded. */
export const FORBIDDEN_PRELOAD = /mermaid/i;
const FAMILY_MODULE = new RegExp(UNDER(MERMAID_FAMILY));
export const CHUNK_BUDGET_BYTES = 700 * 1000;
/** Monolithic third-party chunks allowed over the budget (lazy, loaded only by the feature that needs them). */
export const OVER_BUDGET_ALLOWED = [/^elk-[\w-]+\.js$/];

/** modulepreload hrefs in an index.html, in order. */
export function modulePreloads(html) {
  return [...html.matchAll(/<link\b[^>]*\brel=["']?modulepreload["']?[^>]*>/gi)]
    .map((m) => /\bhref=["']([^"']+)["']/i.exec(m[0])?.[1])
    .filter(Boolean);
}

const OTHER_HOST = /^(?:https?:)?\/\//i;

/** What a style sheet loads: its url(...) and @import targets, data: aside. */
function loadedByCss(css) {
  return [...css.matchAll(/url\(\s*["']?([^"')]+)|@import\s*["']([^"']+)/g)]
    .map((m) => m[1] ?? m[2])
    .filter((target) => !target.startsWith('data:'));
}

function foreignStyles(distDir, html) {
  const problems = [...html.matchAll(/<link\b[^>]*>/gi)]
    .map((m) => /\bhref=["']([^"']+)["']/i.exec(m[0])?.[1])
    .filter((href) => href && OTHER_HOST.test(href))
    .map((href) => `index.html loads ${href} from another host`);
  const assets = join(distDir, 'assets');
  for (const name of existsSync(assets) ? readdirSync(assets).filter((n) => n.endsWith('.css')) : []) {
    for (const target of loadedByCss(readFileSync(join(assets, name), 'utf8'))) {
      if (OTHER_HOST.test(target)) problems.push(`assets/${name} loads ${target} from another host`);
      else if (target.startsWith('/')) problems.push(`assets/${name} names ${target} from the server root`);
    }
  }
  return problems;
}

/** The selector lists of a style sheet, minified or not, one entry per rule; at-rules and keyframe steps are left out. */
export function selectorsOf(css) {
  const found = [];
  const open = [];
  let start = 0;
  const text = css.replace(/\/\*[\s\S]*?\*\//g, '').replace(/"(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*'/g, (q) => q.replace(/[{};]/g, '_'));
  for (let i = 0; i < text.length; i += 1) {
    if (text[i] === '{') {
      const head = text.slice(start, i).trim();
      if (!head.startsWith('@') && !open.some((h) => /^@(?:-\w+-)?keyframes/.test(h))) found.push(head.replace(/\s+/g, ' '));
      open.push(head);
    } else if (text[i] === '}') open.pop();
    if (/[{};]/.test(text[i])) start = i + 1;
  }
  return found;
}

/** Splits a selector list at its own commas, not at those inside `:is(...)`. */
function listOf(selectors) {
  let depth = 0;
  return [...selectors].reduce((parts, c) => {
    if (c === '(') depth += 1;
    if (c === ')') depth -= 1;
    if (c === ',' && depth === 0) parts.push('');
    else parts[parts.length - 1] += c;
    return parts;
  }, ['']).map((s) => s.trim());
}

// The mark first, on <html> or alone, and then only itself or what is inside it: no `+` or `~` may follow it.
const MARK = SCOPE.replace(/[[\]]/g, '\\$&');
const INSIDE = new RegExp(String.raw`^(?::where\(${MARK}\)|(?:html)?${MARK})(?=$|[ .:>[])(?!\s*[+~])`);

/** The selectors of `css` that could match on a page without the mark. */
export function unscopedSelectors(css) {
  return selectorsOf(css).flatMap(listOf).filter((s) => !INSIDE.test(s));
}

/** `--brand-accent` is declared by the design system only, so it tells a sheet that holds the system. */
function toolStyles(distDir, html) {
  const assets = join(distDir, 'assets');
  const problems = [];
  for (const name of existsSync(assets) ? readdirSync(assets).filter((n) => n.endsWith('.css')) : []) {
    const css = readFileSync(join(assets, name), 'utf8');
    if (!css.includes(SCOPE) && !css.includes('--brand-accent:')) continue;
    if (html.replaceAll(new RegExp(`<link[^>]*${SWITCH}>`, 'g'), '').includes(name)) problems.push(`index.html loads assets/${name}, which holds the design system: every page would carry it with the switch off`);
    const loose = unscopedSelectors(css);
    if (loose.length) problems.push(`assets/${name} holds the design system and a selector outside its scope: ${loose[0]}`);
  }
  return problems;
}

/** The server switches the design system on by changing these places; without one of them it would do it by half. */
function switchPlaces(distDir, html) {
  const problems = SHELL_PLACES.filter((place) => html.split(place).length !== 2)
    .map((place) => `index.html must have ${place.trim()} exactly once: the server switches the design system on there`);
  if (!existsSync(join(distDir, ICON))) problems.push(`${ICON} is missing: the browser tab icon with the design system on`);
  return problems;
}

/** The problems found in a built dist directory (empty when it is clean). */
export function checkDist(distDir, chunkModulesFile) {
  const problems = [];
  const indexPath = join(distDir, 'index.html');
  if (!existsSync(indexPath)) return [`${indexPath} not found — run vite build first`];
  if (!existsSync(chunkModulesFile)) return [`${chunkModulesFile} not found — run npm run build (vite.config.js writes it)`];
  const chunkModules = JSON.parse(readFileSync(chunkModulesFile, 'utf8'));
  const html = readFileSync(indexPath, 'utf8');
  problems.push(...foreignStyles(distDir, html), ...toolStyles(distDir, html), ...switchPlaces(distDir, html));
  for (const href of modulePreloads(html)) {
    const file = join(distDir, href.replace(/^\//, '').split('?')[0]);
    if (FORBIDDEN_PRELOAD.test(basename(file))) {
      problems.push(`index.html modulepreloads ${href}, a diagram-library chunk (by name)`);
    } else if (!existsSync(file)) {
      problems.push(`index.html modulepreloads ${href}, which is not in ${distDir}`);
    } else if (FORBIDDEN_PRELOAD.test(readFileSync(file, 'utf8'))) {
      problems.push(`index.html modulepreloads ${href}, which contains diagram-library code`);
    } else {
      const rel = href.replace(/^\//, '').split('?')[0];
      const modules = chunkModules[rel];
      const family = modules?.find((id) => FAMILY_MODULE.test(id));
      if (!modules) problems.push(`index.html modulepreloads ${href}, which the module map does not know (stale map?)`);
      else if (family) problems.push(`index.html modulepreloads ${href}, which holds Mermaid-family module ${family}`);
    }
  }
  const assets = join(distDir, 'assets');
  if (existsSync(assets)) {
    for (const name of readdirSync(assets)) {
      if (!name.endsWith('.js')) continue;
      const size = statSync(join(assets, name)).size;
      if (size > CHUNK_BUDGET_BYTES && !OVER_BUDGET_ALLOWED.some((re) => re.test(name))) {
        problems.push(`assets/${name} is ${(size / 1000).toFixed(2)} kB, over the ${CHUNK_BUDGET_BYTES / 1000} kB chunk budget`);
      }
    }
  }
  return problems;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const dir = resolve(process.argv[2] ?? 'dist');
  const problems = checkDist(dir, resolve(process.argv[3] ?? CHUNK_MODULES_FILE));
  if (problems.length) {
    problems.forEach((p) => console.error(`check-dist: ${p}`));
    process.exit(1);
  }
}
