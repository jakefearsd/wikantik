/** Eight callout tokens; the red ones (failure, danger, bug) are left out, so a name never looks like an error. */
export const NAME_PALETTE = [
  'var(--callout-note)', 'var(--callout-abstract)', 'var(--callout-tip)', 'var(--callout-success)',
  'var(--callout-question)', 'var(--callout-warning)', 'var(--callout-example)', 'var(--callout-quote)',
];

/** A stable unsigned hash of a name. */
export function hashName(name) {
  let h = 0;
  const s = String(name);
  for (let i = 0; i < s.length; i += 1) h = (h * 31 + s.charCodeAt(i)) >>> 0;
  return h;
}

/** The colour of a name (a person, an agent, a label): a pure function of the name, so it is the same everywhere. */
export function colorForName(name) {
  return NAME_PALETTE[hashName(name) % NAME_PALETTE.length];
}
