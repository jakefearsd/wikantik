import { useCallback, useEffect, useState } from 'react';
import { fetchVersionDiff } from '../queries/editor';
import { useToast } from '../hooks/useToast';

/**
 * An outside save merged into the session (§7.4): a toast when `change` ({ source, pageVersion }, or null) arrives, a
 * notice until it is dismissed, and the diff of that page version on request.
 *
 *   shown       the change to show a notice for, or null;  dismiss()
 *   diff        { pageVersion, html, error } of the open diff (html null while loading), or null
 *   openDiff(), closeDiff()
 */
export function useExternalChange(name, change) {
  const toast = useToast();
  const [dismissed, setDismissed] = useState(null);
  const [diff, setDiff] = useState(null);
  useEffect(() => {
    if (change) toast.info(`Updated by ${change.source || 'an outside change'}`);
  }, [change, toast]);
  const shown = change && change !== dismissed ? change : null;

  const openDiff = () => {
    const to = shown.pageVersion;
    setDiff({ pageVersion: to, html: null, error: null });
    fetchVersionDiff(name, to)
      .then((html) => setDiff((cur) => (cur?.pageVersion === to ? { ...cur, html } : cur)))
      .catch((err) => {
        console.warn('[collab] could not load the diff of the outside change', to, err?.message || err);
        setDiff((cur) => (cur?.pageVersion === to ? { ...cur, error: err?.message || 'Could not load the diff' } : cur));
      });
  };
  const dismiss = () => setDismissed(shown);
  const closeDiff = useCallback(() => setDiff(null), []);
  return { shown, dismiss, diff, openDiff, closeDiff };
}
