import { useEffect, useRef, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { MAX_NAMES } from '../utils/pageNameQuery';
import { collectWikiLinkTargets } from '../utils/wikiLinkTargets';
import { fetchMissing, pageKeys } from '../queries/pages';

const CHECK_DELAY_MS = 500;

function sameSet(a, b) {
  if (a.size !== b.size) return false;
  for (const v of a) if (!b.has(v)) return false;
  return true;
}

/**
 * Lowercased names of pages linked from `markdown` that do not exist (or that the caller cannot
 * view). Checked in batches through GET /api/pages?names=, 500 ms after the last edit; results are
 * cached for the editing session so only newly typed targets hit the server. Each batch is a cached query
 * (`pageKeys.missing(chunk)`), so a page write that invalidates the page lists also drops its answer.
 */
export function useMissingPages(markdown) {
  const queryClient = useQueryClient();
  const [missing, setMissing] = useState(() => new Set());
  const known = useRef(new Map()); // lowercased name → exists

  useEffect(() => {
    let cancelled = false;
    const id = setTimeout(() => {
      const targets = collectWikiLinkTargets(markdown);
      const unknown = targets.filter((t) => !known.current.has(t.toLowerCase()));
      const chunks = [];
      for (let i = 0; i < unknown.length; i += MAX_NAMES) chunks.push(unknown.slice(i, i + MAX_NAMES));
      Promise.all(chunks.map((names) => queryClient.fetchQuery({
        queryKey: pageKeys.missing(names),
        queryFn: ({ signal }) => fetchMissing(names, { signal }),
        staleTime: Infinity,
      })))
        .then((results) => {
          const existing = new Set(results.flatMap((r) => (r.pages || []).map((p) => p.name.toLowerCase())));
          unknown.forEach((t) => known.current.set(t.toLowerCase(), existing.has(t.toLowerCase())));
          if (!cancelled) {
            const next = new Set(targets.map((t) => t.toLowerCase()).filter((t) => known.current.get(t) === false));
            // Same contents keep the same Set: consumers (the editor preview's plugin list) re-render on identity.
            setMissing((prev) => (sameSet(prev, next) ? prev : next));
          }
        })
        .catch((err) => console.warn('[missing-pages] existence check failed', err?.message || err));
    }, CHECK_DELAY_MS);
    return () => { cancelled = true; clearTimeout(id); };
  }, [markdown, queryClient]);

  return missing;
}
