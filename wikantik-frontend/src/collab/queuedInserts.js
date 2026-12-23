const ANCHOR_LENGTHS = [40, 12];

/**
 * Where a queued insert goes once the editor is remounted (its offset is stale: the remounted document lacks the user's
 * unsynced text and has everyone else's): next to the text that surrounded it when it was queued, trying the full
 * context, then the text after it, then the text before it, with long and then short anchors. An anchor counts only
 * where it occurs exactly once. With no anchor found it goes at the end of the document — never into someone else's
 * text at a stale offset; with only anchors that occur more than once it is not guessed (null: the caller hands the
 * text back to the user).
 */
export function anchoredInsertPos(text, { before = '', after = '' }) {
  let ambiguous = false;
  /** The one place `probe` occurs, or -1 (absent, or present more than once). */
  const onlyAt = (probe) => {
    const at = text.indexOf(probe);
    if (at < 0) return -1;
    if (text.indexOf(probe, at + 1) >= 0) { ambiguous = true; return -1; }
    return at;
  };
  for (const n of ANCHOR_LENGTHS) {
    const b = before.slice(-n);
    const a = after.slice(0, n);
    if (b && a) {
      const at = onlyAt(b + a);
      if (at >= 0) return at + b.length;
    }
    if (a) {
      const at = onlyAt(a);
      if (at >= 0) return at;
    }
    if (b) {
      const at = onlyAt(b);
      if (at >= 0) return at + b.length;
    }
  }
  return ambiguous ? null : text.length;
}

/** Handed-back insert texts with `find` replaced (first match each); a text left empty (a failed upload) drops out. */
export const replaceInUnplaced = (list, find, replacement) =>
  list.map((t) => (t.includes(find) ? t.replace(find, () => replacement) : t)).filter(Boolean);
