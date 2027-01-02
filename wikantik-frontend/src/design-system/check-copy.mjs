#!/usr/bin/env node
// The check a product's gate runs on its copy of the Simple Agility design system (SDS-41).
//
//   node <the copied folder>/check-copy.mjs [--source <a checkout of simple-agility-design>]
//
// It fails (exit 1) when a file of the copy differs from the list beside it (design-system.lock.json), is gone, or is
// not on the list, and when the list cannot be read. Given a checkout of the system it also warns, without failing,
// when a newer release exists there. It reads files and asks git for tag names; it fetches nothing.
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

export const LIST = 'design-system.lock.json';
const RELEASE = /^v(\d+)\.(\d+)\.(\d+)$/;

/** Every file under `dir`, as paths from `dir` with forward slashes, sorted; the list itself is left out. */
export function filesOf(dir) {
  const found = [];
  const walk = (at) => {
    for (const entry of readdirSync(at, { withFileTypes: true })) {
      const path = join(at, entry.name);
      if (entry.isDirectory()) walk(path);
      else found.push(relative(dir, path).split(sep).join('/'));
    }
  };
  walk(dir);
  return found.filter((name) => name !== LIST).sort();
}

export const hashOf = (path) => createHash('sha256').update(readFileSync(path)).digest('hex');

/** The copy in `dir` against its list: what changed, what is missing, what is not on the list. Throws without a list. */
export function compare(dir) {
  const path = join(dir, LIST);
  if (!existsSync(path)) throw new Error(`no ${LIST} in ${dir}: this folder is not a copy made by bin/copy-into.mjs`);
  let list;
  try {
    list = JSON.parse(readFileSync(path, 'utf8'));
  } catch (e) {
    throw new Error(`${LIST} cannot be read: ${e.message}`, { cause: e });
  }
  if (!list || typeof list.version !== 'string' || !list.files || typeof list.files !== 'object') {
    throw new Error(`${LIST} names no version or no files`);
  }
  const present = filesOf(dir);
  const listed = Object.keys(list.files);
  return {
    version: list.version,
    system: list.system,
    changed: listed.filter((name) => present.includes(name) && hashOf(join(dir, name)) !== list.files[name]),
    missing: listed.filter((name) => !present.includes(name)),
    unknown: present.filter((name) => !listed.includes(name)),
  };
}

const parts = (version) => RELEASE.exec(`v${version}`)?.slice(1).map(Number);
/** True when release `a` is newer than release `b` (both `major.minor.patch`). */
export function newer(a, b) {
  const [x, y] = [parts(a), parts(b)];
  if (!x || !y) return false;
  for (let i = 0; i < 3; i += 1) if (x[i] !== y[i]) return x[i] > y[i];
  return false;
}

/** The newest release (`major.minor.patch`) tagged in the checkout at `source`, or null when there is none to read. */
export function newestRelease(source) {
  if (!source || !existsSync(source)) return null;
  let tags;
  try {
    tags = execFileSync('git', ['-C', source, 'tag', '--list', 'v*'], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] });
  } catch {
    return null; // not a checkout, or no git: the caller says that it did not look
  }
  const versions = tags.split('\n').filter((tag) => RELEASE.test(tag)).map((tag) => tag.slice(1));
  return versions.reduce((best, v) => (best === null || newer(v, best) ? v : best), null);
}

function main(argv) {
  const dir = dirname(fileURLToPath(import.meta.url));
  const at = argv.indexOf('--source');
  const source = at >= 0 ? argv[at + 1] : process.env.SIMPLE_AGILITY_DESIGN;
  let found;
  try {
    found = compare(dir);
  } catch (e) {
    console.error(`design-system: ${e.message}`);
    return 1;
  }
  const problems = [
    ...found.changed.map((name) => `changed: ${name}`),
    ...found.missing.map((name) => `missing: ${name}`),
    ...found.unknown.map((name) => `not on the list: ${name}`),
  ];
  if (problems.length > 0) {
    console.error(`design-system: the copy of ${found.system} ${found.version} in ${dir} is not what was copied in:`);
    for (const line of problems) console.error(`  ${line}`);
    console.error('design-system: change the system in its own repository and copy the new release in (bin/copy-into.mjs); a product never edits its copy, and keeps its own files outside this folder');
    return 1;
  }
  console.log(`design-system: the copy is ${found.system} ${found.version}, as copied in`);
  const newest = newestRelease(source);
  if (newest === null) {
    console.log('design-system: newer release not looked for (no checkout of simple-agility-design given with --source, or none there)');
  } else if (newer(newest, found.version)) {
    console.log(`design-system: warning: ${found.system} ${newest} is released; this copy is ${found.version}`);
  }
  return 0;
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) process.exit(main(process.argv.slice(2)));
