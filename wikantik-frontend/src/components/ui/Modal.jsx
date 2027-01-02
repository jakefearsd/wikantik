import { useRef, useLayoutEffect } from 'react';
import { createPortal } from 'react-dom';

/**
 * Return (or lazily create) the #modal-root node.
 * index.html already contains <div id="modal-root"></div>; this fallback
 * handles test environments or server-side contexts where the node may be absent.
 */
export function getModalRoot() {
  let root = document.getElementById('modal-root');
  if (!root) {
    root = document.createElement('div');
    root.id = 'modal-root';
    document.body.appendChild(root);
  }
  return root;
}

/** Fired on document after a modal enters the top layer, so other top-layer surfaces (toasts) can re-stack above it. */
export const MODAL_OPENED_EVENT = 'wikantik:modal-opened';

/**
 * Modal shell on the native {@code <dialog>} element opened with {@code showModal()}: the browser supplies the focus
 * trap, the inert background, Esc handling and the top layer (so nothing needs a z-index to sit above the page).
 * React stays the source of truth: Esc ('cancel') and backdrop clicks are routed through {@code onClose}.
 * Page scroll is locked by CSS ({@code html:has(dialog.modal-dialog[open])}), not by script.
 *
 * Props:
 *   isOpen     {boolean}        Whether the modal is visible.
 *   onClose    {() => void}     Called on Esc key or backdrop click.
 *   children   {React.ReactNode}
 *   labelledBy {string}         id of the element that labels this dialog.
 *   className  {string}         Optional extra class on the dialog element.
 *   testId     {string}         Optional data-testid on the dialog element.
 *   style      {object}         Optional inline style on the dialog element.
 */
export default function Modal({ isOpen, onClose, children, labelledBy, className, testId, style }) {
  const dialogRef = useRef(null);
  const onCloseRef = useRef(onClose);
  useLayoutEffect(() => { onCloseRef.current = onClose; });

  // A layout effect: the dialog must be open before the browser paints (and before callers query it).
  useLayoutEffect(() => {
    if (!isOpen) return undefined;
    const dialog = dialogRef.current;
    if (!dialog) return undefined;

    const opener = document.activeElement;
    const open = () => {
      if (dialog.open) return;
      try {
        dialog.showModal();
      } catch (e) {
        console.warn('[Modal] showModal() failed; showing the dialog non-modally', e);
        dialog.setAttribute('open', '');
      }
      document.dispatchEvent(new Event(MODAL_OPENED_EVENT));
    };
    open();

    // Esc: keep the dialog open and let the owner decide (some callers refuse to close mid-save).
    const onCancel = (e) => {
      e.preventDefault();
      onCloseRef.current?.();
    };
    // A browser can close a modal without a cancelable 'cancel' (a second Esc press); React still says open, so
    // reopen it and report the close request.
    const onNativeClose = () => {
      // A close event on an open dialog is stale: StrictMode's cleanup closed it, the event was queued, and the
      // re-run effect reopened it before the event arrived. Only a dialog that is really closed reports a close.
      if (dialog.open) return;
      open();
      onCloseRef.current?.();
    };
    dialog.addEventListener('cancel', onCancel);
    dialog.addEventListener('close', onNativeClose);

    return () => {
      dialog.removeEventListener('cancel', onCancel);
      dialog.removeEventListener('close', onNativeClose);
      if (dialog.open && typeof dialog.close === 'function') dialog.close();
      if (opener && typeof opener.focus === 'function' && opener.isConnected) opener.focus();
    };
  }, [isOpen]);

  if (!isOpen) return null;

  // The dialog is its own content box, so a click whose target is the dialog but whose point lies outside its
  // rectangle landed on the ::backdrop.
  const onDialogClick = (e) => {
    if (e.target !== e.currentTarget) return;
    const r = e.currentTarget.getBoundingClientRect();
    const outside = e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom;
    if (outside) onCloseRef.current?.();
  };

  const classes = ['modal-content', 'modal-dialog', className].filter(Boolean).join(' ');

  return createPortal(
    <dialog
      ref={dialogRef}
      aria-modal="true"
      aria-labelledby={labelledBy}
      data-testid={testId}
      className={classes}
      style={style}
      onClick={onDialogClick}
    >
      {children}
    </dialog>,
    getModalRoot(),
  );
}
