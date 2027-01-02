import { useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import Field from './Field';

const CLEAR_KEY = '__simple_agility_clear__';
const GAP = 2;
const EDGE = 8;
const MAX_HEIGHT_PX = 256;
const QUERY_PAUSE_MS = 200;

/**
 * Places the open list from the input's rectangle, in viewport coordinates: under the input and as wide as it, above it
 * when there is not room below but more above, and never wider than the viewport.
 */
function placeList(input, list) {
  const box = input.getBoundingClientRect();
  const { innerWidth, innerHeight } = window;
  const width = Math.min(box.width, innerWidth - 2 * EDGE);
  const left = Math.max(EDGE, Math.min(box.left, innerWidth - EDGE - width));
  const roomBelow = innerHeight - box.bottom - GAP - EDGE;
  const roomAbove = box.top - GAP - EDGE;
  const opensUp = roomBelow < Math.min(list.scrollHeight, MAX_HEIGHT_PX) && roomAbove > roomBelow;
  const room = Math.max(0, Math.floor(opensUp ? roomAbove : roomBelow));
  Object.assign(list.style, {
    left: `${left}px`,
    width: `${width}px`,
    top: opensUp ? 'auto' : `${box.bottom + GAP}px`,
    bottom: opensUp ? `${innerHeight - box.top + GAP}px` : 'auto',
    maxHeight: `min(16rem, ${room}px)`,
  });
}

/** Rows in display order: ungrouped first, then each group in order of first appearance. */
function arrange(options) {
  const ungrouped = options.filter((o) => !o.group);
  const names = [...new Set(options.filter((o) => o.group).map((o) => o.group))];
  const groups = names.map((name) => ({ name, items: options.filter((o) => o.group === name) }));
  return { ungrouped, groups, flat: [...ungrouped, ...groups.flatMap((g) => g.items)] };
}

/**
 * A searchable single-choice control (ARIA 1.2 combobox with a listbox popup). The list stays in the DOM next to the
 * input (not in a portal, so it works inside a native dialog) but is shown as a manual popover with fixed placement
 * from the input's rectangle: it sits in the top layer, above a modal dialog, and no scrolling ancestor clips it. An
 * option's `icon` is decorative: the option is named by its label (and hint).
 *
 * With `onQueryChange` the matching is the caller's (a search on the server): the component does not filter `options`,
 * calls `onQueryChange('')` when the list is opened and `onQueryChange(typed)` once typing pauses for 200 ms. The caller
 * sets `loading` in that same call and clears it with the answer. From a keystroke until that answer the list shows
 * "Searching…" and no option, and Enter chooses nothing, so nothing from an older search can be chosen; when the answer
 * arrives the first row is active. `searchFailed` shows "Could not search" in an empty list. In this mode the chosen
 * option's label stays shown when the options change, and a polite live region says how many results came (or that
 * the search failed), never "Searching…".
 */
export default function Combobox({
  id, label, hideLabel = false, value, onChange, options, placeholder = '', clearable = false,
  clearLabel = 'None', disabled = false, hint, error, onQueryChange, loading = false, searchFailed = false,
}) {
  const baseId = useId();
  const listId = `${baseId}-list`;
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState(null);
  const [active, setActive] = useState(0);
  const [moved, setMoved] = useState(false);
  const listRef = useRef(null);
  const inputRef = useRef(null);
  const [picked, setPicked] = useState(null); // the last option chosen, for its label once the options change
  const pauseTimer = useRef(null);
  // Search mode: 'pause' while typing has not yet paused, 'asked' once the caller has been asked (answered when it is
  // no longer `loading`), null when nothing was asked.
  const [pending, setPending] = useState(null);
  const queryChangeRef = useRef(onQueryChange);
  // A layout effect, so a click right after a redraw never runs the function from the render before it.
  useLayoutEffect(() => { queryChangeRef.current = onQueryChange; }, [onQueryChange]);
  useEffect(() => () => clearTimeout(pauseTimer.current), []);
  const ask = (text, wait) => {
    if (!queryChangeRef.current) return;
    clearTimeout(pauseTimer.current);
    const askNow = () => { setPending('asked'); setActive(0); setMoved(false); queryChangeRef.current?.(text); };
    if (!wait) { askNow(); return; }
    setPending('pause');
    pauseTimer.current = setTimeout(askNow, QUERY_PAUSE_MS);
  };
  const searching = !!onQueryChange && (pending === 'pause' || (pending === 'asked' && loading));

  const remembered = onQueryChange && picked && picked.value === value ? picked : null;
  const selected = options.find((o) => o.value === value) || remembered;
  const needle = (query || '').trim().toLowerCase();
  const matchesNeedle = (o) => o.label.toLowerCase().includes(needle) || (o.hint || '').toLowerCase().includes(needle);
  let matching = options;
  if (searching) matching = [];
  else if (needle && !onQueryChange) matching = options.filter(matchesNeedle);
  const { ungrouped, groups, flat } = arrange(matching);
  // Search mode only: what the polite live region says while the list is open, so a screen reader hears the search.
  // Only the result is spoken, never "Searching…" on each keystroke.
  let announcement = '';
  if (open && !searching) {
    if (searchFailed) announcement = 'Could not search';
    else if (pending === 'asked' && !loading) {
      announcement = flat.length === 0 ? 'No results' : `${flat.length} result${flat.length === 1 ? '' : 's'}`;
    }
  }
  let emptyText = 'No matches';
  if (searching || loading) emptyText = 'Searching…';
  else if (searchFailed) emptyText = 'Could not search';
  const clearRow = clearable && !needle && !searching ? { value: null, label: clearLabel, key: CLEAR_KEY } : null;
  const rows = clearRow ? [clearRow, ...flat] : flat;
  const rowIndex = (opt) => rows.indexOf(opt);
  const optionId = (index) => `${baseId}-opt-${index}`;
  const activeRow = open && rows.length ? Math.min(active, rows.length - 1) : -1;

  // Shown in the top layer and placed before paint; placed again when anything scrolls, the window resizes or the rows
  // change.
  useLayoutEffect(() => {
    const list = listRef.current;
    const input = inputRef.current;
    if (!open || !list || !input) return undefined;
    if (typeof list.showPopover === 'function' && !list.matches?.(':popover-open')) {
      try {
        list.showPopover();
      } catch (e) {
        console.debug('[combobox] could not show the list as a popover; it is shown in place', e);
      }
    }
    const reposition = () => placeList(input, list);
    reposition();
    window.addEventListener('scroll', reposition, true);
    window.addEventListener('resize', reposition);
    return () => {
      window.removeEventListener('scroll', reposition, true);
      window.removeEventListener('resize', reposition);
    };
  }, [open, rows.length]);

  useEffect(() => {
    if (activeRow < 0) return;
    listRef.current?.querySelector(`[id="${optionId(activeRow)}"]`)?.scrollIntoView({ block: 'nearest' });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeRow, open]);

  const openList = () => {
    if (disabled) return;
    if (!open) {
      const chosenIndex = clearRow && value === null ? 0 : rows.findIndex((r) => r.value === value && r !== clearRow);
      setActive(Math.max(chosenIndex, 0));
      setMoved(false);
      setOpen(true);
      ask('', false);
    }
  };
  const close = () => { clearTimeout(pauseTimer.current); setPending(null); setOpen(false); setQuery(null); setMoved(false); };
  // With the list closed the box shows the chosen label, and after a choice nothing in it is selected: what is typed
  // then starts a fresh query rather than extending the label. While open and untyped the box is empty and the label
  // shows as its placeholder, so typing always starts a fresh query however the browser left the selection.
  const typedPart = (text) => {
    const shown = selected ? selected.label : '';
    return !open && shown && text.startsWith(shown) ? text.slice(shown.length) : text;
  };
  const choose = (row) => { if (row !== clearRow) setPicked(row); onChange(row.value); close(); };

  const onKeyDown = (e) => {
    if (disabled) return;
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      if (!open) { openList(); return; }
      const step = e.key === 'ArrowDown' ? 1 : -1;
      setMoved(true);
      setActive((i) => Math.max(0, Math.min(rows.length - 1, i + step)));
    } else if (e.key === 'Enter') {
      if (open) {
        e.preventDefault();
        if (searching) return; // nothing shown yet is an answer to what was typed
        if (activeRow >= 0 && (moved || needle)) choose(rows[activeRow]);
        else close();
      }
    } else if (e.key === 'Escape') {
      if (open) { e.preventDefault(); e.stopPropagation(); close(); }
    } else if (e.key === 'Tab') {
      close();
    }
  };

  const renderOption = (opt) => {
    const index = rowIndex(opt);
    const isSelected = opt === clearRow ? value === null : opt.value === value;
    return (
      <li
        key={opt === clearRow ? CLEAR_KEY : `${index}:${opt.value}`}
        id={optionId(index)}
        role="option"
        aria-selected={isSelected}
        className={`ui-combobox-option${index === activeRow ? ' is-active' : ''}${isSelected ? ' is-selected' : ''}`}
        onMouseDown={(e) => { e.preventDefault(); choose(opt); }}
        onMouseMove={() => { setMoved(true); setActive(index); }}
      >
        {opt.icon && <span className="ui-combobox-icon" aria-hidden="true">{opt.icon}</span>}
        <span className="ui-combobox-label">{opt.label}</span>
        {opt.hint && <span className="ui-combobox-hint">{opt.hint}</span>}
      </li>
    );
  };

  return (
    <Field id={id} label={label} hideLabel={hideLabel} hint={hint} error={error}>
      {(fieldProps) => (
        <div className="ui-combobox">
          <input
            {...fieldProps}
            ref={inputRef}
            type="text"
            role="combobox"
            autoComplete="off"
            className="ui-select ui-combobox-input"
            aria-expanded={open}
            aria-controls={listId}
            aria-activedescendant={activeRow >= 0 ? optionId(activeRow) : undefined}
            aria-autocomplete="list"
            placeholder={open && query === null && selected ? selected.label : placeholder}
            disabled={disabled}
            value={open ? (query ?? '') : (selected ? selected.label : '')}
            onChange={(e) => {
              const text = typedPart(e.target.value);
              setQuery(text); setActive(0); setMoved(false); setOpen(true);
              ask(text.trim(), true);
            }}
            onFocus={(e) => e.target.select()}
            onClick={openList}
            onKeyDown={onKeyDown}
            onBlur={close}
          />
          {onQueryChange && <div className="sr-only ui-combobox-live" aria-live="polite">{announcement}</div>}
          {open && (
            <ul
              id={listId}
              ref={listRef}
              popover="manual"
              role="listbox"
              aria-label={label}
              className="ui-combobox-list"
              onMouseDown={(e) => e.preventDefault()}
            >
              {rows.length === 0 && (
                <li className="ui-combobox-empty" role="presentation">
                  {emptyText}
                </li>
              )}
              {clearRow && renderOption(clearRow)}
              {ungrouped.map(renderOption)}
              {groups.map((g) => (
                <li key={g.name} role="presentation">
                  <ul role="group" aria-label={g.name} className="ui-combobox-group">
                    <li role="presentation" className="ui-combobox-group-label" aria-hidden="true">{g.name}</li>
                    {g.items.map(renderOption)}
                  </ul>
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
    </Field>
  );
}
