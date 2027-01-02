import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import Icon from './Icon';

/** Where an open list goes, in window coordinates: below its button, else above it, else as low as fits; never off an edge. */
export function placeList(button, list, align, view) {
  const gap = 2;
  const edge = 4;
  let top = button.bottom + gap;
  if (top + list.height > view.height - edge) {
    const above = button.top - gap - list.height;
    top = above >= edge ? above : Math.max(edge, view.height - edge - list.height);
  }
  const wanted = align === 'start' ? button.left : button.right - list.width;
  const left = Math.max(edge, Math.min(wanted, view.width - edge - list.width));
  return { top, left };
}

/**
 * A button that opens a list of actions. Arrows, Home and End move focus; Escape returns focus to the button. The list
 * is placed in the window, not inside its container, so a scrolling container (the board) cannot cut it off; it closes
 * when anything scrolls or the window is resized.
 *
 * The button shows `icon` and is named by `label`; with `children` it shows those instead (a labelled button such as
 * the top bar's Create), styled by `buttonClassName`. `buttonRef` receives the button, `onOpen()` runs each time the
 * list opens, and `busy` disables the button and marks it busy; `disabled` disables it with no such mark, and
 * `describedBy` is the id of the text that says why. An item may carry `hint` (text shown after its name,
 * such as a key) and `shortcut` (that key, for assistive technology).
 */
export default function Menu({
  label, icon = 'more', items, align = 'end', children, buttonClassName = 'ui-menu-button', buttonRef: outerRef, onOpen,
  busy = false, disabled = false, describedBy,
}) {
  const [open, setOpen] = useState(false);
  const rootRef = useRef(null);
  const buttonRef = useRef(null);
  const itemRefs = useRef([]);
  const focusAt = useRef('first');
  const listRef = useRef(null);

  // Placement is measured once the list is in the page and written straight to it (a new list each time it opens).
  useLayoutEffect(() => {
    if (!open) return undefined;
    const el = listRef.current;
    const at = placeList(buttonRef.current.getBoundingClientRect(), el.getBoundingClientRect(), align,
      { width: window.innerWidth, height: window.innerHeight });
    Object.assign(el.style, { position: 'fixed', top: `${at.top}px`, left: `${at.left}px`, right: 'auto' });
    const close = (e) => { if (e.type === 'resize' || !el.contains(e.target)) setOpen(false); };
    window.addEventListener('scroll', close, true);
    window.addEventListener('resize', close);
    return () => { window.removeEventListener('scroll', close, true); window.removeEventListener('resize', close); };
  }, [open, align]);

  const enabled = () => items.map((it, i) => (it.disabled ? -1 : i)).filter((i) => i >= 0);

  useEffect(() => {
    if (!open) return undefined;
    const list = enabled();
    const target = focusAt.current === 'last' ? list[list.length - 1] : list[0];
    if (target !== undefined) itemRefs.current[target]?.focus();
    const onDown = (e) => { if (!rootRef.current.contains(e.target)) setOpen(false); };
    document.addEventListener('mousedown', onDown);
    return () => document.removeEventListener('mousedown', onDown);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);

  const move = (from, step) => {
    const list = enabled();
    if (!list.length) return;
    const pos = list.indexOf(from);
    itemRefs.current[list[(pos + step + list.length) % list.length]]?.focus();
  };

  const show = (at) => {
    focusAt.current = at;
    if (!open) onOpen?.();
    setOpen(true);
  };

  const onButtonKey = (e) => {
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      show(e.key === 'ArrowUp' ? 'last' : 'first');
    }
  };

  const onItemKey = (e, index) => {
    const list = enabled();
    if (e.key === 'ArrowDown') { e.preventDefault(); move(index, 1); }
    else if (e.key === 'ArrowUp') { e.preventDefault(); move(index, -1); }
    else if (e.key === 'Home') { e.preventDefault(); itemRefs.current[list[0]]?.focus(); }
    else if (e.key === 'End') { e.preventDefault(); itemRefs.current[list[list.length - 1]]?.focus(); }
    else if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); setOpen(false); buttonRef.current.focus(); }
    else if (e.key === 'Tab') setOpen(false);
  };

  return (
    <div className="ui-menu" ref={rootRef}>
      <button
        type="button"
        ref={(el) => { buttonRef.current = el; if (outerRef) outerRef.current = el; }}
        className={buttonClassName}
        aria-haspopup="menu"
        aria-expanded={open}
        aria-label={label}
        disabled={busy || disabled}
        aria-busy={busy ? 'true' : undefined}
        aria-describedby={describedBy}
        onClick={() => (open ? setOpen(false) : show('first'))}
        onKeyDown={onButtonKey}
      >
        {children ?? <Icon name={icon} />}
      </button>
      {open && (
        <div role="menu" aria-label={label} ref={listRef} className={`ui-menu-list ui-menu-list-${align}`}>
          {items.map((it, i) => (
            <button
              key={it.id}
              type="button"
              role="menuitem"
              ref={(el) => { itemRefs.current[i] = el; }}
              className={`ui-menu-item${it.danger ? ' is-danger' : ''}${it.divided ? ' is-divided' : ''}`}
              disabled={it.disabled}
              aria-label={it.hint ? it.label : undefined}
              aria-keyshortcuts={it.shortcut}
              onKeyDown={(e) => onItemKey(e, i)}
              onClick={() => { setOpen(false); buttonRef.current.focus(); it.onSelect(); }}
            >
              {it.label}{it.hint && <span className="ui-menu-hint" aria-hidden="true">{it.hint}</span>}
            </button>
          ))}
        </div>
      )}
    </div>
  );
}
