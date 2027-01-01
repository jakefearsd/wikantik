import { useCallback, useEffect, useRef, useState } from 'react';

/**
 * The design approval of the page the editor shows (DPA-50). The load and every save of this editor `record` what they
 * were answered (no approval clears it); a page version the editor learns of without saving it (someone else's publish,
 * a merged outside write, a rejoin on a newer page) reloads it, on a page that has one: without one there is nothing to
 * go stale, and no call to make.
 *
 *   approval, version        for page `name`: the object, and the page version it was answered for
 *   record(approval, version)
 *   moveTo(newName)          the page was renamed under the session (called during render)
 *   ownPublish(promise)      this editor's publish, so its own `published` event is not reloaded; returns the promise
 *
 * `loadPage(name)` is the editor's own page call: this hook imports no API client (src/queries boundary).
 */
export function usePageApproval(name, { published, externalChange, basePageVersion, loadPage }) {
  const [entry, setEntry] = useState(null);
  const loadPageRef = useRef(loadPage);
  useEffect(() => { loadPageRef.current = loadPage; });
  const nameRef = useRef(name);
  useEffect(() => { nameRef.current = name; });
  const seqRef = useRef(0); // the latest record or reload wins
  const versionRef = useRef(null);
  const approvedRef = useRef(false); // the last answer carried an approval
  const ownRef = useRef(null);

  const record = useCallback((approval, version) => {
    seqRef.current += 1;
    versionRef.current = version ?? null;
    approvedRef.current = !!approval;
    setEntry({ name: nameRef.current, approval, version });
  }, []);

  const reload = useCallback((version) => {
    if (!approvedRef.current) return;
    const seq = ++seqRef.current;
    const asked = nameRef.current;
    const current = () => seq === seqRef.current && asked === nameRef.current;
    const known = version ?? versionRef.current;
    versionRef.current = known;
    loadPageRef.current(asked)
      .then((page) => {
        if (!current()) return;
        approvedRef.current = !!page?.approval;
        setEntry({ name: asked, approval: page?.approval, version: known ?? page?.version });
      })
      .catch((err) => {
        console.warn('[editor] could not reload the page approval', err?.message || err);
        if (current()) setEntry(null);
      });
  }, []);

  useEffect(() => {
    if (!published) return;
    // the event of my own publish may arrive before its answer
    Promise.resolve(ownRef.current)
      .catch((err) => {
        console.warn('[editor] publish failed before its approval was read', err?.message || err);
        return null;
      })
      .then((res) => {
        if (res?.ok && res.pageVersion != null && res.pageVersion === published.pageVersion) return;
        reload(published.pageVersion);
      });
  }, [published, reload]);

  useEffect(() => {
    if (externalChange) reload(externalChange.pageVersion);
  }, [externalChange, reload]);

  // a (re)join on a page newer than the approval was answered for: its `published` event is not replayed
  useEffect(() => {
    if (versionRef.current != null && basePageVersion > versionRef.current) reload(basePageVersion);
  }, [basePageVersion, reload]);

  const moveTo = (newName) => setEntry((e) => e && { ...e, name: newName });
  const ownPublish = useCallback((promise) => { ownRef.current = promise; return promise; }, []);
  const mine = entry?.name === name ? entry : null;
  return { approval: mine?.approval, version: mine?.version, record, moveTo, ownPublish };
}
