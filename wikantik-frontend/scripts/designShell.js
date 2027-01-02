// What the page shell (index.html) needs so that the server can switch the Simple Agility design system on
// (`wikantik.ui.designSystem`). The build writes the system's style sheet into the shell as a link that is `disabled`,
// which a browser does not fetch, and adds the system's icon. Switched on, the server changes three things in the HTML
// it sends (wikantik-rest, SpaShellHtml.withDesignSystem): the mark on <html>, the link, the icon. turnOn() is the same
// change for the development server (WIKANTIK_UI_DESIGN_SYSTEM=true npm run dev) and for tools without the Java server.
// scripts/check-dist.js holds the build to the three places.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { SCOPE_ATTRIBUTE } from './toolScope.js';

export const SHEET_ENTRY = 'design-system';
const SHEETS = 'src/styles/design-system.js';
const MARK = 'src/design-system/marks/wiki.svg';
export const ICON = 'favicon-design.svg';
export const SWITCH = ' data-design-sheet disabled';

export const SHELL_PLACES = ['<html', `${SWITCH}>`, 'href="/favicon.svg"'];

/** The shell with the design system on. */
export function turnOn(html) {
  return html.replace(/<html\b/, `<html ${SCOPE_ATTRIBUTE}`)
    .replace(SWITCH, ' data-design-sheet')
    .replace('href="/favicon.svg"', `href="/${ICON}"`);
}

const link = (href) => `  <link rel="stylesheet" crossorigin href="${href}"${SWITCH}>\n  `;

/** The faces a page needs at once with the system on: its own everywhere, the one of running text on a wiki page. */
const FACES = ['dm-sans-latin-wght-normal.woff2', 'source-serif-4-latin-wght-normal.woff2'];

const ask = (file) => `<link rel="preload" as="font" type="font/woff2" crossorigin href="/assets/${file}">`;

/**
 * Asks for the faces before the style sheets that name them are read, so that text is seldom drawn in another face
 * first and moved when they arrive. It is a script of the shell, because the server knows nothing of it, and stands
 * before every style sheet, because a script waits for those. The addresses are written as in a link: the server puts
 * its context path in front of them there. It does nothing on a page without the mark.
 */
export const facesEarly = ([face, text]) => `<script>
      if ( document.documentElement.hasAttribute( '${SCOPE_ATTRIBUTE}' ) ) {
        document.head.insertAdjacentHTML( 'beforeend', '${ask(face)}' );
        if ( /\\/(?:wiki\\/[^/]+)?$/.test( location.pathname ) ) document.head.insertAdjacentHTML( 'beforeend', '${ask(text)}' );
      }
    </script>
    `;

/** The Vite plugin. The link comes last in the head: the system's rules follow the wiki's. */
export function designShell() {
  let serving = false;
  return {
    name: 'design-shell',
    config: () => ({ build: { rolldownOptions: { input: { index: 'index.html', [SHEET_ENTRY]: SHEETS } } } }),
    configResolved(config) { serving = config.command === 'serve'; },
    configureServer(server) {
      server.middlewares.use(`/${ICON}`, (_req, res) => {
        res.setHeader('Content-Type', 'image/svg+xml');
        res.end(readFileSync(resolve(server.config.root, MARK)));
      });
    },
    generateBundle(_options, bundle) {
      // The entry only gathers the style sheets; nothing loads the empty script that is left of it.
      for (const [file, chunk] of Object.entries(bundle)) {
        if (chunk.type === 'chunk' && chunk.name === SHEET_ENTRY && !chunk.code.trim()) delete bundle[file];
      }
      this.emitFile({ type: 'asset', fileName: ICON, source: readFileSync(MARK) });
    },
    transformIndexHtml: {
      order: 'post',
      handler(html, { bundle }) {
        if (serving) {
          // The development server has one address per sheet, and the script that loads them all.
          const on = process.env.WIKANTIK_UI_DESIGN_SYSTEM === 'true';
          return on ? turnOn(html).replace('</head>', `  <script type="module" src="/${SHEETS}"></script>\n  </head>`) : html;
        }
        const sheet = Object.values(bundle).find((f) => f.type === 'asset' && f.names?.includes(`${SHEET_ENTRY}.css`));
        if (!sheet) throw new Error('design-shell: the build has no style sheet of the design system');
        const faces = FACES.map((name) => Object.values(bundle).find((f) => f.type === 'asset' && f.names?.includes(name)));
        if (faces.includes(undefined)) throw new Error(`design-shell: the build has not every face of ${FACES}`);
        const early = facesEarly(faces.map((f) => f.fileName.split('/').pop()));
        return html.replace('<link rel="icon"', () => `${early}<link rel="icon"`).replace('</head>', `${link(`/${sheet.fileName}`)}</head>`);
      },
    },
  };
}
