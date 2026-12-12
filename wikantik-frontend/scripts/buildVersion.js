// The frontend build version: a content hash of everything that can end up in the bundle, plus the app version.
// vite.config.js stamps it into the bundle (__BUILD_VERSION__), index.html and build-version.txt. Identical inputs
// give an identical build, and the version changes exactly when the shipped frontend or the app version does.
// Pure and deterministic: files are hashed in sorted relative-POSIX-path order as raw bytes (no line-ending
// normalisation); mtimes, absolute paths, node_modules, dist and coverage never enter the hash.
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';

// Test-only files under src/: nothing shipped imports them (verified by grep; keep that true), so changing
// them must not change the build. Mirrors coverage.exclude in vite.config.js, plus fixtures and snapshots.
const TEST_ONLY = [
  /\.test\.jsx?$/,
  /^src\/test\//,
  /^src\/bench\//,
  /^src\/setupTests\.js$/,
  /(^|\/)__fixtures__\//,
  /(^|\/)__snapshots__\//,
];

const ROOT_FILES = [ 'index.html', 'package-lock.json', 'vite.config.js', 'scripts/buildVersion.js' ];

// Relative POSIX paths of every file under `rel` (a directory of `root`), skipping any node_modules directory.
function walk( root, rel ) {
  const abs = join( root, rel );
  if ( !existsSync( abs ) ) return [];
  const found = [];
  for ( const entry of readdirSync( abs, { withFileTypes: true } ) ) {
    const path = rel + '/' + entry.name;
    if ( entry.isDirectory() ) {
      if ( entry.name !== 'node_modules' ) found.push( ...walk( root, path ) );
    } else if ( entry.isFile() ) {
      found.push( path );
    }
  }
  return found;
}

// The scripts/ modules vite.config.js imports (`from './scripts/x.js'`).
function importedScripts( root ) {
  const config = readFileSync( join( root, 'vite.config.js' ), 'utf8' );
  return [ ...config.matchAll( /from\s+['"]\.\/(scripts\/[^'"]+)['"]/g ) ].map( ( m ) => m[ 1 ] );
}

/** True for a path under the root that is test-only and so left out of the hash (see TEST_ONLY). */
export function isTestOnly( rel ) {
  return TEST_ONLY.some( ( re ) => re.test( rel ) );
}

export function computeBuildVersion( { root, appVersion } ) {
  const files = new Set( [
    ...walk( root, 'src' ).filter( ( f ) => !TEST_ONLY.some( ( re ) => re.test( f ) ) ),
    ...walk( root, 'public' ),
    ...ROOT_FILES.filter( ( f ) => existsSync( join( root, f ) ) ),
    ...importedScripts( root ),
  ] );
  const hash = createHash( 'sha256' );
  // Locale-independent code-unit order.
  for ( const rel of [ ...files ].sort( ( a, b ) => ( a < b ? -1 : a > b ? 1 : 0 ) ) ) {
    hash.update( rel + '\0' );
    hash.update( readFileSync( join( root, rel ) ) );
    hash.update( '\0' );
  }
  hash.update( String( appVersion ) );
  return hash.digest( 'hex' ).slice( 0, 16 );
}
