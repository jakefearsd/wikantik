import { useState, useCallback, useMemo, useRef, useEffect, createContext } from 'react';
import { MODAL_OPENED_EVENT } from './Modal';

export const ToastContext = createContext(null);

const AUTO_DISMISS_MS = 5000;
const MAX_TOASTS = 4;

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
    document.addEventListener(MODAL_OPENED_EVENT, raise);
    return () => document.removeEventListener(MODAL_OPENED_EVENT, raise);
  }, [toasts]);

  const dismiss = useCallback((id) => {
    clearTimeout(timers.current[id]);
    delete timers.current[id];
    setToasts(prev => prev.filter(t => t.id !== id));
  }, []);

  const addToast = useCallback((type, message, { stay = false, action = null, autoDismiss = false } = {}) => {
    setToasts(prev => {
      // Dedupe: if the most-recent toast has same type+message, skip
      const last = prev[prev.length - 1];
      if (last && last.type === type && last.message === message && !action) {
        return prev;
      }

      const id = _nextId++;
      const next = [...prev, { id, type, message, action }];

      // Stack cap: drop oldest if over limit
      const capped = next.length > MAX_TOASTS ? next.slice(next.length - MAX_TOASTS) : next;

      // If oldest was dropped, clear its timer
      if (next.length > MAX_TOASTS) {
        const dropped = next[0];
        clearTimeout(timers.current[dropped.id]);
        delete timers.current[dropped.id];
      }

      // Schedule auto-dismiss for success and info (not error), unless asked to stay (a toast carrying a link or an action)
      if (type !== 'error' && !stay && (!action || autoDismiss)) {
        timers.current[id] = setTimeout(() => {
          clearTimeout(timers.current[id]);
          delete timers.current[id];
          setToasts(curr => curr.filter(t => t.id !== id));
        }, AUTO_DISMISS_MS);
      }

      return capped;
    });
  }, []);

  // `{ stay: true }` keeps a success or info toast until it is dismissed (an error always stays). `{ action: { label,
  // run } }` adds a button (Undo) that runs once and dismisses the toast, which stays until then, unless `autoDismiss: true`
  // (a hint the person may ignore: it goes as an ordinary toast does).
  const success = useCallback((message, options) => addToast('success', message, options), [addToast]);
  const error = useCallback((message) => addToast('error', message), [addToast]);
  const info = useCallback((message, options) => addToast('info', message, options), [addToast]);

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
            {toast.action && (
              <button type="button" className="btn btn-sm" onClick={() => { dismiss(toast.id); toast.action.run(); }}>
                {toast.action.label}
              </button>
            )}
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
