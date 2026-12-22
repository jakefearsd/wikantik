import { useEffect, useMemo, useRef, useState } from 'react';
import { useRecentChanges, usePageNameSearch } from '../queries/pages';
import { useTypeaheadSearch } from '../queries/search';
import { useAuth } from '../hooks/useAuth';
import { useRecentlyViewed } from '../hooks/useRecentlyViewed';
import { useCommands, useRunCommand } from '../commands/useCommands';
import { useGuardedNavigate } from '../navigation/NavigationGuardProvider';
import { useNewPage } from '../newpage/NewPageProvider';
import { fuzzyRank } from '../utils/fuzzy';
import { beautify } from '../utils/beautify';
import { formatKeys } from '../utils/keyHints';
import Icon from './ui/Icon';

const BASE = (typeof window !== 'undefined' && window.__WIKANTIK_BASE__) || '';
const ROW_ICONS = { page: 'page', fulltext: 'search', search: 'search', create: 'plus' };
const NOT_SELECTABLE = new Set(['error', 'section']);
const ACTIONS = new Set(['search', 'create']);

const section = (label) => ({ kind: 'section', key: `s:${label}`, label });
const pageRow = (kind, prefix, { name, title }) => ({ kind, key: `${prefix}:${name}`, name, label: title || beautify(name) });
const toEntry = (p) => ({ name: p.name, title: p.title });

function commandRows(commands, term) {
  const rows = commands
    .map((c) => ({ c, r: fuzzyRank(c.title, term) }))
    .filter((x) => x.r >= 0)
    .sort((a, b) => a.r - b.r || a.c.title.localeCompare(b.c.title))
    .map(({ c }) => ({ kind: 'command', key: `c:${c.id}`, command: c, label: c.title }));
  return rows.length ? [section('Commands'), ...rows] : rows;
}

function recentRows(entries) {
  const rows = entries.map((e) => pageRow('page', 'r', e));
  return rows.length ? [section('Recent'), ...rows] : rows;
}

/** Page matches, then full-text matches not already listed, then the search / create actions (rendered in the footer). */
function queryRows({ term, pages, fullText, pageError }) {
  const out = [];
  if (pages.length || pageError) out.push(section('Pages'));
  if (pageError) out.push({ kind: 'error', key: 'err', label: 'Page search failed' });
  pages.forEach((p) => out.push(pageRow('page', 'p', p)));
  const extra = fullText.filter((f) => !pages.some((p) => p.name === f.name));
  if (extra.length) out.push(section('Full-text matches'));
  extra.forEach((f) => out.push(pageRow('fulltext', 'f', f)));
  out.push({ kind: 'search', key: 'search', label: `Search full text for “${term}”` });
  const exact = pages.some((p) => p.name.toLowerCase() === term.replace(/\s+/g, '').toLowerCase());
  if (!exact) out.push({ kind: 'create', key: 'create', label: `Create page “${term}”` });
  return out;
}

/**
 * The Ctrl-K / Ctrl-P palette: page-name and full-text search, recent pages, and (after a leading `>`) commands.
 * `mode` ('pages' | 'commands') seeds the input and re-seeds it when the prop changes while open; the parent
 * owns visibility and `onClose`. Enter on a page row opens it; Ctrl/Cmd-Enter opens it in a new tab.
 */
export default function QuickOverlay({ mode = 'pages', onClose }) {
  const seedFor = (m) => (m === 'commands' ? '>' : '');
  const [query, setQuery] = useState(seedFor(mode));
  // The typed term, delayed: page names after 80 ms of quiet, full text after 200 ms. The queries key on these.
  const [pageTerm, setPageTerm] = useState('');
  const [textTerm, setTextTerm] = useState('');
  const [focused, setFocused] = useState(0);
  // Re-seed when the mode changes while open (Ctrl-P over Ctrl-K): adjust during render, not in an effect.
  const [seededMode, setSeededMode] = useState(mode);
  if (mode !== seededMode) {
    setSeededMode(mode);
    setQuery(seedFor(mode));
    setFocused(0);
  }
  const inputRef = useRef(null);
  const go = useGuardedNavigate();
  const { openNewPage } = useNewPage();
  const runCommand = useRunCommand();
  const commands = useCommands();
  const { user } = useAuth();
  const login = user?.loginPrincipal || null;
  const { items: recentlyViewed } = useRecentlyViewed({ login, enabled: !!login });

  const isCommand = query.startsWith('>');
  const term = (isCommand ? query.slice(1) : query).trim();

  const listRef = useRef(null);
  useEffect(() => { inputRef.current?.focus(); }, []);

  useEffect(() => {
    if (isCommand || !term) return undefined; // rows ignore the matches when there is no term
    const id = setTimeout(() => setPageTerm(term), 80);
    return () => clearTimeout(id);
  }, [term, isCommand]);

  useEffect(() => {
    if (isCommand || !term) return undefined;
    const id = setTimeout(() => setTextTerm(term), 200);
    return () => clearTimeout(id);
  }, [term, isCommand]);

  // A debounced term only queries while it is still what is typed: a stale one (cleared, then retyped) waits.
  const recentQuery = useRecentChanges(8, { enabled: !login && !isCommand });
  const recentChanges = useMemo(() => (recentQuery.data?.changes || []).map((c) => c.name), [recentQuery.data]);
  const pageQuery = usePageNameSearch(pageTerm, { enabled: !isCommand && pageTerm === term });
  const textQuery = useTypeaheadSearch(textTerm, { enabled: !isCommand && textTerm === term });
  const pageError = pageQuery.isError;
  const pages = useMemo(() => (pageQuery.data?.pages || []).map(toEntry), [pageQuery.data]);
  const fullText = useMemo(() => (textQuery.data?.results || []).map(toEntry), [textQuery.data]);

  useEffect(() => {
    if (recentQuery.error) console.warn('[quick-overlay] recent changes unavailable', recentQuery.error?.message || recentQuery.error);
  }, [recentQuery.error]);
  useEffect(() => {
    if (pageQuery.error) console.warn('[quick-overlay] page search failed', pageQuery.error?.message || pageQuery.error);
  }, [pageQuery.error]);
  useEffect(() => {
    if (textQuery.error) console.warn('[quick-overlay] full-text search failed', textQuery.error?.message || textQuery.error);
  }, [textQuery.error]);

  const rows = useMemo(() => {
    if (isCommand) return commandRows(commands, term);
    if (!term) {
      return recentRows(login
        ? recentlyViewed.map((i) => ({ name: i.slug, title: i.title }))
        : recentChanges.map((n) => ({ name: n })));
    }
    return queryRows({ term, pages, fullText, pageError });
  }, [isCommand, commands, term, login, recentlyViewed, recentChanges, pages, fullText, pageError]);

  const results = rows.filter((r) => !ACTIONS.has(r.kind));
  const actions = rows.filter((r) => ACTIONS.has(r.kind));
  const selectable = [...results, ...actions].filter((r) => !NOT_SELECTABLE.has(r.kind));
  const current = selectable[Math.min(focused, selectable.length - 1)];

  const activate = (row, { newTab = false } = {}) => {
    if (!row) return;
    if (row.kind === 'page' || row.kind === 'fulltext') {
      if (newTab) { window.open(`${BASE}/wiki/${row.name}`, '_blank', 'noopener'); return; }
      onClose();
      go(`/wiki/${row.name}`);
    } else if (row.kind === 'search') {
      onClose();
      go(`/search?q=${encodeURIComponent(term)}`);
    } else if (row.kind === 'create') {
      onClose();
      openNewPage(term);
    } else if (row.kind === 'command') {
      onClose();
      runCommand(row.command.id);
    }
  };

  // Keep the keyboard-selected row visible when arrowing through a list taller than the panel. Only arrow keys
  // scroll: a hover-driven focus change must not nudge the list under the pointer.
  const keyboardMove = useRef(false);
  useEffect(() => {
    if (!keyboardMove.current) return;
    keyboardMove.current = false;
    listRef.current?.querySelector('.focused')?.scrollIntoView?.({ block: 'nearest' });
  }, [current]);

  const renderRow = (row) => (
    <QuickRow key={row.key} row={row} focused={row === current}
              onHover={() => setFocused(selectable.indexOf(row))} onActivate={() => activate(row)} />
  );

  const onKeyDown = (e) => {
    if (e.key === 'Escape') { e.preventDefault(); onClose(); }
    else if (e.key === 'ArrowDown') { e.preventDefault(); keyboardMove.current = true; setFocused((f) => Math.min(f + 1, selectable.length - 1)); }
    else if (e.key === 'ArrowUp') { e.preventDefault(); keyboardMove.current = true; setFocused((f) => Math.max(f - 1, 0)); }
    else if (e.key === 'Enter') { e.preventDefault(); activate(current, { newTab: e.ctrlKey || e.metaKey }); }
  };

  return (
    <div className="search-overlay" data-testid="search-overlay"
         onClick={(e) => e.target === e.currentTarget && onClose()}>
      <div className="search-dialog quick-overlay" role="dialog" aria-label="Go to page or run a command">
        <input ref={inputRef} className="search-input" data-testid="search-overlay-input" type="text"
               placeholder="Go to page…  (type > for commands)" value={query}
               onChange={(e) => { setQuery(e.target.value); setFocused(0); }} onKeyDown={onKeyDown}
               aria-controls="quick-overlay-rows" />
        {/* One listbox, two visual parts: the results scroll; the search/create actions sit in a footer pinned
            below them so they never scroll out of view. Keyboard order runs straight through both. */}
        <div className="quick-overlay-list" id="quick-overlay-rows" role="listbox" ref={listRef}>
          <div className="search-results quick-overlay-results" role="none">{results.map(renderRow)}</div>
          {actions.length > 0 && (
            <div className="quick-overlay-footer" role="none">
              {results.length > 0 && <div className="quick-divider" data-testid="quick-divider" aria-hidden="true" />}
              {actions.map(renderRow)}
            </div>
          )}
        </div>
      </div>
    </div>
  );
}

/** One overlay entry: a section header, the error notice, or a selectable row. */
function QuickRow({ row, focused, onHover, onActivate }) {
  if (row.kind === 'section') {
    return <div className="quick-section" data-testid="quick-section" aria-hidden="true">{row.label}</div>;
  }
  if (row.kind === 'error') {
    return (
      <div className="search-empty quick-row-error" data-testid="quick-row" data-kind="error"
           role="option" aria-disabled="true" aria-selected="false">{row.label}</div>
    );
  }
  const keys = row.command?.keys;
  return (
    <button type="button" role="option" aria-selected={focused}
            className={`search-result-item quick-row quick-row-${row.kind}${focused ? ' focused' : ''}`}
            data-testid="quick-row" data-kind={row.kind}
            data-page-name={row.name} data-command-id={row.command?.id}
            onMouseEnter={onHover} onClick={onActivate}>
      {ROW_ICONS[row.kind] && <Icon name={ROW_ICONS[row.kind]} size={15} className="quick-row-icon" />}
      <span className="quick-row-text">
        <span className="quick-row-title">{row.label}</span>
        {row.name && row.name !== row.label && <span className="quick-row-name">{row.name}</span>}
      </span>
      {keys && <kbd className="search-view-all-kbd quick-row-kbd">{formatKeys(keys)}</kbd>}
    </button>
  );
}
