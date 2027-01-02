import { useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import Avatar from './Avatar';
import Icon from './Icon';
import { MODAL_OPENED_EVENT } from './Modal';

const GAP = 2;
const EDGE = 4;
/** The room a panel needs to be worth opening on a side; with less, and more on the other side, it opens the other way. */
const WORTH = 160;
/** At or under this width the panel is a sheet: as wide as the screen, less the edges. */
export const SHEET_WIDTH = 600;

/**
 * Where the open panel goes, in window coordinates. `want` is 'down' (below the button), 'up' (above it, for a button
 * in a bar at the bottom of the screen) or 'auto' (below, else above). It goes the wanted way unless that side has less
 * room than the panel needs and the other has more. `maxHeight` is the room on the side chosen: the panel scrolls
 * inside it. On a narrow screen the panel is a sheet that takes the width.
 */
export function placeIdentityPanel(button, panel, want, view) {
  const below = view.height - button.bottom - GAP - EDGE;
  const above = button.top - GAP - EDGE;
  const room = { down: below, up: above };
  const first = want === 'up' ? 'up' : 'down';
  const other = first === 'up' ? 'down' : 'up';
  const need = Math.min(panel.height, WORTH);
  let direction = first;
  if (want === 'auto' && panel.height > below) direction = above > below ? 'up' : 'down';
  else if (room[first] < need && room[other] > room[first]) direction = other;

  const sheet = view.width <= SHEET_WIDTH;
  const width = sheet ? view.width - 2 * (EDGE * 2) : panel.width;
  const wanted = button.right - width;
  const left = sheet ? EDGE * 2 : Math.max(EDGE, Math.min(wanted, view.width - EDGE - width));
  const at = { direction, left, width, sheet, maxHeight: room[direction] };
  if (direction === 'down') at.top = button.bottom + GAP;
  else at.bottom = view.height - button.top + GAP;
  return at;
}

function signInLine(signIn) {
  if (!signIn) return null;
  if (signIn.via === 'suite') {
    const suite = typeof signIn.suite === 'string' && signIn.suite.trim() ? signIn.suite.trim() : 'Simple Agility';
    return signIn.provider ? `Signed in with ${suite} (${signIn.provider})` : `Signed in with ${suite}`;
  }
  if (signIn.via === 'password') return 'Signed in with this tool\'s own password';
  return null;
}

/**
 * The one identity at the top right of every screen a signed-in person sees: a button that names the person, and a
 * panel that holds, in this order, who they are (name, `detail`, how they signed in, their role here), the
 * application's own menu, the way to the other tools, and Sign out, always last and apart. Everything shown comes from
 * props; it fetches nothing and names no product.
 *
 * Props: `name` (required); `detail` (an address or login name); `signIn` ({ via: 'suite', suite?, provider? } or
 * { via: 'password' }; `suite` names the sign-in the person used, default "Simple Agility", for an install with its own); `role` (a short line: what the person is in this tool); `toolName` (names the application's
 * group); `appItems` (the application's menu, whole: { id, label, onSelect | href, icon?, disabled?, divided? });
 * `links` (the other tools, never the one the person is in: { label, href }); `onSignOut` (the tool does the sign-out); `placement` ('down', 'up' for a
 * button in a bottom bar, or 'auto'); `compact` (the avatar alone in the button, for a narrow bar; the accessible name
 * is the same). Arrows, Home and End move through every item; Escape returns focus to the button; Tab leaves and
 * closes. The panel is placed in the window; it closes when anything else scrolls, the window is resized or a modal
 * opens. A long menu scrolls inside the panel while the who part and Sign out stay in view.
 */
export default function IdentityMenu({
  name, detail, signIn, role, toolName, appItems, links, onSignOut, placement = 'down', compact = false,
}) {
  const [open, setOpen] = useState(false);
  const rootRef = useRef(null);
  const buttonRef = useRef(null);
  const panelRef = useRef(null);
  const focusAt = useRef('first');
  const panelId = useId();
  const appId = useId();
  const [direction, setDirection] = useState(placement === 'up' ? 'up' : 'down');

  const itemEls = () => [...panelRef.current.querySelectorAll('[role="menuitem"]:not(:disabled)')];

  // Placement is measured once the panel is in the page (at its natural size) and written straight to it.
  useLayoutEffect(() => {
    if (!open) return undefined;
    const el = panelRef.current;
    const box = el.getBoundingClientRect();
    const at = placeIdentityPanel(buttonRef.current.getBoundingClientRect(), { width: box.width, height: box.height },
      placement, { width: window.innerWidth, height: window.innerHeight });
    setDirection(at.direction);
    Object.assign(el.style, {
      position: 'fixed', left: `${at.left}px`, right: 'auto', maxHeight: `${Math.max(0, at.maxHeight)}px`,
      top: at.top === undefined ? 'auto' : `${at.top}px`, bottom: at.bottom === undefined ? 'auto' : `${at.bottom}px`,
      width: at.sheet ? `${at.width}px` : '',
    });
    const close = (e) => { if (e.type === 'resize' || !el.contains(e.target)) setOpen(false); };
    window.addEventListener('scroll', close, true);
    window.addEventListener('resize', close);
    return () => { window.removeEventListener('scroll', close, true); window.removeEventListener('resize', close); };
  }, [open, placement]);

  useEffect(() => {
    if (!open) return undefined;
    const items = itemEls();
    (focusAt.current === 'last' ? items[items.length - 1] : items[0])?.focus({ preventScroll: true });
    const onDown = (e) => { if (!rootRef.current.contains(e.target)) setOpen(false); };
    const onModal = () => setOpen(false);
    document.addEventListener('mousedown', onDown);
    document.addEventListener(MODAL_OPENED_EVENT, onModal);
    return () => {
      document.removeEventListener('mousedown', onDown);
      document.removeEventListener(MODAL_OPENED_EVENT, onModal);
    };
  }, [open]);

  const show = (at) => { focusAt.current = at; setOpen(true); };

  const onButtonKey = (e) => {
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      show(e.key === 'ArrowUp' ? 'last' : 'first');
    }
  };

  const onPanelKey = (e) => {
    const items = itemEls();
    const at = items.indexOf(document.activeElement);
    const go = (i) => { e.preventDefault(); items[(i + items.length) % items.length]?.focus(); };
    if (e.key === 'ArrowDown') go(at + 1);
    else if (e.key === 'ArrowUp') go(at < 0 ? items.length - 1 : at - 1);
    else if (e.key === 'Home') go(0);
    else if (e.key === 'End') go(items.length - 1);
    else if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); setOpen(false); buttonRef.current.focus(); }
    else if (e.key === 'Tab') setOpen(false);
  };

  const choose = (run) => () => { setOpen(false); buttonRef.current.focus(); run?.(); };

  const line = signInLine(signIn);
  const hasApp = Array.isArray(appItems) && appItems.length > 0;
  const hasLinks = Array.isArray(links) && links.length > 0;

  return (
    <div className="ui-identity" ref={rootRef}>
      <button
        type="button"
        ref={buttonRef}
        className={`ui-identity-button${compact ? ' is-compact' : ''}`}
        aria-haspopup="menu"
        aria-expanded={open}
        aria-controls={open ? panelId : undefined}
        onClick={() => (open ? setOpen(false) : show('first'))}
        onKeyDown={onButtonKey}
      >
        <Avatar name={name} size="sm" decorative />
        {/* The name is the button's own text: what is seen is always in it, with "Signed in as" for a screen reader. */}
        <span className="sr-only">{compact ? `Signed in as ${name}` : 'Signed in as '}</span>
        {!compact && <span className="ui-identity-name">{name}</span>}
        <Icon name="chevron-down" />
      </button>
      {open && (
        <div
          role="menu"
          id={panelId}
          ref={panelRef}
          aria-label={name}
          data-placement={direction}
          className="ui-identity-panel"
          onKeyDown={onPanelKey}
        >
          <div role="group" aria-label="Signed in" className="ui-identity-who">
            <Avatar name={name} decorative />
            <div className="ui-identity-lines">
              <span className="ui-identity-who-name">{name}</span>
              {detail && <span className="ui-identity-line">{detail}</span>}
              {line && <span className="ui-identity-line">{line}</span>}
              {role && <span className="ui-identity-line ui-identity-role">{role}</span>}
            </div>
          </div>
          <div className="ui-identity-body">
            {hasApp && (
              <div role="group" aria-labelledby={appId}>
                <span id={appId} className="ui-identity-heading">{toolName || 'Application'}</span>
                {appItems.map((it) => <Item key={it.id} item={it} choose={choose} />)}
              </div>
            )}
            {hasLinks && (
              <div role="group" aria-label="Other tools">
                <span className="ui-identity-heading" aria-hidden="true">Other tools</span>
                {links.map((l) => <Item key={`${l.href} ${l.label}`} item={l} choose={choose} />)}
              </div>
            )}
          </div>
          <div className="ui-identity-foot">
            <button type="button" role="menuitem" className="ui-menu-item ui-identity-item" onClick={() => { setOpen(false); onSignOut?.(); }}>
              <Icon name="sign-out" />Sign out
            </button>
          </div>
        </div>
      )}
    </div>
  );
}

function Item({ item, choose }) {
  const cls = `ui-menu-item ui-identity-item${item.divided ? ' is-divided' : ''}`;
  const inner = <>{item.icon && <Icon name={item.icon} />}{item.label}</>;
  if (item.href && !item.disabled) {
    return <a role="menuitem" className={cls} href={item.href} onClick={choose(item.onSelect)}>{inner}</a>;
  }
  return <button type="button" role="menuitem" className={cls} disabled={item.disabled} onClick={choose(item.onSelect)}>{inner}</button>;
}
