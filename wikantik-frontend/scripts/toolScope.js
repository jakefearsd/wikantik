// Keeps the Simple Agility design system inside a page that has it switched on. Its style sheets are written for a whole
// page (`:root`, `body`, bare `a`, `.btn`) and share token and class names with globals.css. This PostCSS step rewrites
// every selector of the sheets named by isToolSheet() so that it applies only where <html> carries the mark the server
// writes (src/tools/designOn.js). With the switch off nothing matches. The copied files themselves are never changed.
//
// scripts/check-dist.js holds the built style sheets to the same rule.

/** The mark on <html> of a page with the design system on. The server writes it (SpaShellHtml.withDesignSystem). */
export const SCOPE_ATTRIBUTE = 'data-design-system';
export const SCOPE = `[${SCOPE_ATTRIBUTE}]`;
const ROOT = `html${SCOPE}`;

const DARK = '[data-theme="dark"]';
const KEYFRAMES_PREFIX = 'tool-';

/** The sheets that are scoped: the system's own, and the wiki's rules on its tokens. */
export function isToolSheet(file) {
  return /\/src\/(?:design-system\/styles|styles\/tools)\/[^/]+\.css$/.test((file ?? '').replaceAll('\\', '/').split('?')[0]);
}

/**
 * `selector` limited to a page with the mark. What names the page itself outweighs the same rule in globals.css. A
 * selector with a class gains the mark's weight, so it wins over the same class in globals.css whatever loads first;
 * one without (`a`, `*`) keeps its weight, so it cannot win over a class.
 */
export function scopeSelector(selector) {
  const s = selector.replace(/\s+/g, ' ').trim();
  if (s === DARK) return ROOT + DARK;
  if (s.startsWith(`${DARK} `) && !s.slice(DARK.length).includes('data-theme')) return ROOT + s;
  const page = /^(?::root|html)(?=$|[\s:])/.exec(s);
  if (page) return ROOT + s.slice(page[0].length);
  if (/^body(?=$|[\s>.:])/.test(s)) return `${ROOT} ${s}`;
  if (/^(?::root|:scope|html|body)(?![\w-])/.test(s) || s.includes('data-theme')) throw new Error(`toolScope: no rule for the selector "${s}"`);
  return s.replace(/:where\([^)]*\)/g, '').includes('.') ? `${SCOPE} ${s}` : `:where(${SCOPE}) ${s}`;
}

/** The PostCSS plugin. Keyframes get names of their own: their names are global, and globals.css has the same ones. */
export function toolScope() {
  return {
    postcssPlugin: 'tool-scope',
    Once(root) {
      if (!isToolSheet(root.source?.input?.file)) return;
      const keyframes = new Set();
      root.walkAtRules(/keyframes$/i, (at) => { keyframes.add(at.params); at.params = KEYFRAMES_PREFIX + at.params; });
      root.walkRules((rule) => {
        if (/keyframes$/i.test(rule.parent?.name ?? '')) return;
        rule.selector = rule.selectors.map(scopeSelector).join(',\n');
      });
      root.walkDecls(/^animation(?:-name)?$/, (decl) => {
        decl.value = decl.value.replace(/[\w-]+/g, (word) => (keyframes.has(word) ? KEYFRAMES_PREFIX + word : word));
      });
    },
  };
}
