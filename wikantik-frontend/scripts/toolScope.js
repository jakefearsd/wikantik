// Keeps the Simple Agility design system inside the tool screens. Its style sheets are written for a whole page
// (`:root`, `body`, bare `a`, `.btn`), and share token and class names with globals.css, so loaded as they are they
// would restyle articles. This PostCSS step rewrites every selector of the sheets named by isToolSheet() so that it
// applies only to an element marked SCOPE and what is inside it. The copied files themselves are never changed.
//
// scripts/check-dist.js holds the built style sheets to the same rule.

/** The mark of a tool screen: App.jsx and ToolScope.jsx set it, nothing else may. */
export const SCOPE_ATTRIBUTE = 'data-tool-scope';
export const SCOPE = `[${SCOPE_ATTRIBUTE}]`;

const DARK = '[data-theme="dark"]';
/** globals.css has this very rule, and its subject is the page itself, which no scope can hold. */
const LEFT_TO_GLOBALS = ['html:has(dialog.modal-dialog[open])'];
const PAGE = /^(?::root|html|body)(?![\w-])/;
const KEYFRAMES_PREFIX = 'tool-';

/** The sheets that are scoped: the system's own, and the product's rules for the tool screens. */
export function isToolSheet(file) {
  return /\/src\/(?:design-system\/styles|styles\/tools)\/[^/]+\.css$/.test((file ?? '').replaceAll('\\', '/').split('?')[0]);
}

/**
 * `selector` limited to the scope, or null when the rule is left to globals.css. The page's own elements become the
 * scope element. A selector with a class gains the scope's weight, so it wins over the same class in globals.css
 * whatever loads first; one without (`a`, `*`) keeps its weight, so it cannot win over a class.
 */
export function scopeSelector(selector) {
  const s = selector.replace(/\s+/g, ' ').trim();
  if (LEFT_TO_GLOBALS.includes(s)) return null;
  if (s === DARK) return `${DARK} ${SCOPE}`;
  if (s.startsWith(`${DARK} `)) {
    const rest = scopeSelector(s.slice(DARK.length + 1));
    return rest && `${DARK} ${rest}`;
  }
  if (/^(?::root|html|body)$/.test(s)) return SCOPE;
  if (s.startsWith(':scope')) return SCOPE + s.slice(':scope'.length);
  if (PAGE.test(s) || s.includes('data-theme')) throw new Error(`toolScope: no rule for the selector "${s}"`);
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
        const scoped = rule.selectors.map(scopeSelector).filter(Boolean);
        if (scoped.length) rule.selector = scoped.join(',\n');
        else rule.remove();
      });
      root.walkDecls(/^animation(?:-name)?$/, (decl) => {
        decl.value = decl.value.replace(/[\w-]+/g, (word) => (keyframes.has(word) ? KEYFRAMES_PREFIX + word : word));
      });
    },
  };
}
