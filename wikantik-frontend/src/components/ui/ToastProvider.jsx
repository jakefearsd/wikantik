import { useState, useCallback, useMemo, useRef, useEffect, createContext } from 'react';
import { MODAL_OPENED_EVENT } from './Modal';

export const ToastContext = createContext(null);

// The dialogs of the design system announce themselves under this name. It is written here, not imported: the system's
// dialog would come into the chunk every reader loads. A test holds it to the copy's own name.
const OPENED_EVENTS = [MODAL_OPENED_EVENT, 'simple-agility:modal-opened'];
const AUTO_DISMISS_MS = 5000;
const MAX_TOASTS = 4;

// Module-wide counter: toast ids stay unique across provider instances (e.g. in tests).
let _nextId = 1;

export function ToastProvider({ children }) {
  const [toasts, setToasts] = useState([]);
  const timers = useRef({});
  const containerRef = useRef(null);

  // The container is a manual popover so it lives in the top layer, above an open modal <dialog>. The top layer
  // stacks by insertion time: re-show it when toasts change and whenever a modal opens, so it is always on top.
  useEffect(() => {
    const raise = () => {
      const el = containerRef.current;
      if (!el || typeof el.showPopover !== 'function') return;
      try {
        if (el.matches(':popover-open')) {
          // Already shown: restack only when a modal could be covering it (re-showing disturbs the live region).
          if (!document.querySelector('dialog.modal-dialog[open]')) return;
          el.hidePopover();
        }
        el.showPopover();
      } catch (e) {
        console.debug('[toasts] could not raise the toast popover into the top layer', e);
      }
    };
    raise();
    OPENED_EVENTS.forEach((name) => document.addEventListener(name, raise));
    return () => OPENED_EVENTS.forEach((name) => document.removeEventListener(name, raise));
  }, [toasts]);

  // Mirrors `toasts` synchronously: timers and ids are decided here, never inside a state updater (React may run an
  // updater twice, which leaked a timer and an id).
  const toastsRef = useRef([]);
  const publish = useCallback((next) => {
    toastsRef.current = next;
    setToasts(next);
  }, []);

  const dismiss = useCallback((id) => {
    clearTimeout(timers.current[id]);
    delete timers.current[id];
    publish(toastsRef.current.filter(t => t.id !== id));
  }, [publish]);

  // No timer outlives the provider.
  useEffect(() => {
    const pending = timers.current;
    return () => {
      Object.values(pending).forEach(clearTimeout);
    };
  }, []);

  const addToast = useCallback((type, message) => {
    const prev = toastsRef.current;
    // Dedupe: if the most-recent toast has same type+message, skip
    const last = prev[prev.length - 1];
    if (last && last.type === type && last.message === message) return;

    const id = _nextId++;
    const next = [...prev, { id, type, message }];

    // Stack cap: drop oldest if over limit, and clear its timer
    if (next.length > MAX_TOASTS) {
      const dropped = next[0];
      clearTimeout(timers.current[dropped.id]);
      delete timers.current[dropped.id];
    }
    const capped = next.length > MAX_TOASTS ? next.slice(next.length - MAX_TOASTS) : next;

    // Schedule auto-dismiss for success and info (not error)
    if (type !== 'error') {
      timers.current[id] = setTimeout(() => dismiss(id), AUTO_DISMISS_MS);
    }

    publish(capped);
  }, [dismiss, publish]);

  const success = useCallback((message) => addToast('success', message), [addToast]);
  const error = useCallback((message) => addToast('error', message), [addToast]);
  const info = useCallback((message) => addToast('info', message), [addToast]);

  // Stable identity: consumers list `toast` in effect deps, and a new object per render re-ran them on every toast.
  const value = useMemo(() => ({ success, error, info, dismiss }), [success, error, info, dismiss]);

  return (
    <ToastContext.Provider value={value}>
      {children}
      <div ref={containerRef} popover="manual" className="wk-toast-container" aria-live="polite">
        {toasts.map(toast => (
          <div
            key={toast.id}
            className={`wk-toast wk-toast-${toast.type}`}
            role={toast.type === 'error' ? 'alert' : 'status'}
          >
            <span className="wk-toast-message">{toast.message}</span>
            <button
              className="wk-toast-dismiss"
              aria-label="Dismiss"
              onClick={() => dismiss(toast.id)}
            >
              &times;
            </button>
          </div>
        ))}
      </div>
    </ToastContext.Provider>
  );
}
