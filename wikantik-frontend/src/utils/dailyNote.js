const pad = (n) => String(n).padStart(2, '0');

/** Local-date page name `YYYY-MM-DD` (the browser's time zone, not UTC). */
export function dailyNoteName(date = new Date()) {
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

/** Long human date for the note's heading, e.g. "Monday, 21 December 2026"; `locale` undefined means the browser's. */
export function dailyNoteTitle(date = new Date(), locale = undefined) {
  return date.toLocaleDateString(locale, { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' });
}

/**
 * A new daily note: an ordinary article tagged daily-note (no page type or server change). `journal` files it
 * under the `journal` cluster; pass it only when that cluster exists.
 */
export function buildDailyNote(date, { journal = false, locale } = {}) {
  const name = dailyNoteName(date);
  const title = dailyNoteTitle(date, locale);
  const initialMetadata = { type: 'article', date: name, tags: ['daily-note'], title };
  if (journal) initialMetadata.cluster = 'journal';
  return { name, initialMetadata, initialContent: `# ${title}\n\n` };
}

let inFlight = null;

/** Navigate (guarded) to today's note: open it if it exists, else start it as a new page saved on first save. */
export function openDailyNote(opts) {
  // A repeat invocation (double hotkey press) while the lookup is pending shares it instead of navigating twice.
  if (inFlight) return inFlight;
  inFlight = run(opts).finally(() => { inFlight = null; });
  return inFlight;
}

async function run({ api, go, now = new Date(), locale }) {
  const name = dailyNoteName(now);
  let exists;
  try {
    exists = ((await api.listPages({ names: [name], limit: 1 }))?.pages ?? []).some((p) => p.name === name);
  } catch (err) {
    // Unknown whether the note exists: open the editor plainly, never seed new-page boilerplate over it.
    console.warn('[daily-note] existence check failed for ' + name, err?.message || err);
    go(`/edit/${name}`);
    return;
  }
  if (exists) { go(`/edit/${name}`); return; }
  let journal = false;
  try {
    journal = ((await api.listClusters())?.clusters ?? []).some((c) => c.name === 'journal');
  } catch (err) {
    console.warn('[daily-note] cluster list unavailable', err?.message || err);
  }
  const { initialMetadata, initialContent } = buildDailyNote(now, { journal, locale });
  go(`/edit/${name}`, { state: { initialMetadata, initialContent } });
}
