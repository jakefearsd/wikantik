import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import Modal, { MODAL_OPENED_EVENT } from './Modal';

beforeEach(() => {
  // Remove any leftover portal root between tests
  const existing = document.getElementById('modal-root');
  if (existing) existing.remove();
});

afterEach(() => {
  const existing = document.getElementById('modal-root');
  if (existing) existing.remove();
});

describe('Modal', () => {
  it('renders nothing when isOpen is false', () => {
    render(
      <Modal isOpen={false} onClose={() => {}} labelledBy="dlg-title">
        <span>Content</span>
      </Modal>,
    );
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.queryByText('Content')).toBeNull();
  });

  it('renders dialog with correct ARIA attributes when open', () => {
    render(
      <Modal isOpen={true} onClose={() => {}} labelledBy="my-title">
        <span>Hello</span>
      </Modal>,
    );
    const dialog = screen.getByRole('dialog');
    expect(dialog).toBeTruthy();
    expect(dialog.getAttribute('aria-modal')).toBe('true');
    expect(dialog.getAttribute('aria-labelledby')).toBe('my-title');
  });

  it('opens as a native modal dialog via showModal()', () => {
    const spy = vi.spyOn(HTMLDialogElement.prototype, 'showModal');
    render(
      <Modal isOpen={true} onClose={() => {}} labelledBy="dlg-title">
        <span>Content</span>
      </Modal>,
    );
    // Focus trapping, the inert background and the top layer are the browser's job once showModal() ran
    // (happy-dom does not emulate Tab cycling), so assert the contract: a real <dialog>, opened modally.
    expect(spy).toHaveBeenCalledOnce();
    const dialog = screen.getByRole('dialog');
    expect(dialog.tagName).toBe('DIALOG');
    expect(dialog.hasAttribute('open')).toBe(true);
    spy.mockRestore();
  });

  it('closes the native dialog when isOpen turns false', () => {
    const { rerender } = render(
      <Modal isOpen={true} onClose={() => {}} labelledBy="dlg-title"><span>Content</span></Modal>,
    );
    const dialog = screen.getByRole('dialog');
    const spy = vi.spyOn(dialog, 'close');
    rerender(<Modal isOpen={false} onClose={() => {}} labelledBy="dlg-title"><span>Content</span></Modal>);
    expect(spy).toHaveBeenCalled();
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('routes the dialog cancel event (Esc) through onClose and keeps React in charge', () => {
    const onClose = vi.fn();
    render(
      <Modal isOpen={true} onClose={onClose} labelledBy="dlg-title">
        <span>Content</span>
      </Modal>,
    );
    const cancel = new Event('cancel', { cancelable: true });
    fireEvent(screen.getByRole('dialog'), cancel);
    expect(cancel.defaultPrevented).toBe(true); // the browser must not close it itself
    expect(onClose).toHaveBeenCalledOnce();
    expect(screen.getByRole('dialog')).toBeTruthy(); // still open: only the owner's state change closes it
  });

  it('reopens and reports when the browser closes the dialog without a cancelable cancel', () => {
    const onClose = vi.fn();
    render(
      <Modal isOpen={true} onClose={onClose} labelledBy="dlg-title">
        <span>Content</span>
      </Modal>,
    );
    const dialog = screen.getByRole('dialog');
    dialog.close(); // fires 'close'
    expect(onClose).toHaveBeenCalledOnce();
    expect(dialog.hasAttribute('open')).toBe(true);
  });

  it('ignores a stale close event that arrives after the dialog was reopened (StrictMode remount)', () => {
    // StrictMode runs cleanup (dialog.close(), whose 'close' event browsers queue as a task) then the effect again
    // (showModal()); the queued event then lands on an open dialog and must not report a close.
    const onClose = vi.fn();
    render(
      <Modal isOpen={true} onClose={onClose} labelledBy="dlg-title">
        <span>Content</span>
      </Modal>,
    );
    const dialog = screen.getByRole('dialog');
    expect(dialog.open).toBe(true);
    dialog.dispatchEvent(new Event('close'));
    expect(onClose).not.toHaveBeenCalled();
    expect(dialog.open).toBe(true);
  });

  it('calls onClose when the backdrop (a click on the dialog outside its box) is clicked', () => {
    const onClose = vi.fn();
    render(
      <Modal isOpen={true} onClose={onClose} labelledBy="dlg-title">
        <span>Content</span>
      </Modal>,
    );
    // happy-dom lays nothing out (every rect is 0x0), so a point at (-1,-1) is outside the dialog box.
    fireEvent.click(screen.getByRole('dialog'), { clientX: -1, clientY: -1 });
    expect(onClose).toHaveBeenCalledOnce();
  });

  it('does NOT call onClose when clicking inside modal content', () => {
    const onClose = vi.fn();
    render(
      <Modal isOpen={true} onClose={onClose} labelledBy="dlg-title">
        <button>Inner Button</button>
      </Modal>,
    );
    fireEvent.click(screen.getByText('Inner Button'), { clientX: -1, clientY: -1 });
    expect(onClose).not.toHaveBeenCalled();
  });

  it('returns focus to the opener when it closes', () => {
    const opener = document.createElement('button');
    document.body.appendChild(opener);
    opener.focus();
    const { rerender } = render(
      <Modal isOpen={true} onClose={() => {}} labelledBy="dlg-title"><button>Inner</button></Modal>,
    );
    screen.getByText('Inner').focus();
    rerender(<Modal isOpen={false} onClose={() => {}} labelledBy="dlg-title"><button>Inner</button></Modal>);
    expect(document.activeElement).toBe(opener);
    opener.remove();
  });

  it('names its event for the system, not for a product', () => {
    expect(MODAL_OPENED_EVENT).toBe('simple-agility:modal-opened');
  });

  it('announces itself so top-layer toasts can restack', () => {
    const seen = vi.fn();
    document.addEventListener(MODAL_OPENED_EVENT, seen);
    render(<Modal isOpen={true} onClose={() => {}} labelledBy="dlg-title"><span>x</span></Modal>);
    document.removeEventListener(MODAL_OPENED_EVENT, seen);
    expect(seen).toHaveBeenCalledOnce();
  });

  it('portals the modal into #modal-root', () => {
    render(
      <Modal isOpen={true} onClose={() => {}} labelledBy="dlg-title">
        <span>Portaled</span>
      </Modal>,
    );
    const modalRoot = document.getElementById('modal-root');
    expect(modalRoot).toBeTruthy();
    expect(modalRoot.querySelector('dialog')).toBeTruthy();
  });

  it('applies optional className to the content element', () => {
    render(
      <Modal isOpen={true} onClose={() => {}} labelledBy="dlg-title" className="my-modal">
        <span>Content</span>
      </Modal>,
    );
    const dialog = screen.getByRole('dialog');
    expect(dialog.classList.contains('my-modal')).toBe(true);
  });

  it('applies optional style to the content element', () => {
    render(
      <Modal isOpen={true} onClose={() => {}} labelledBy="dlg-title" style={{ maxWidth: '480px' }}>
        <span>Content</span>
      </Modal>,
    );
    const dialog = screen.getByRole('dialog');
    expect(dialog).toHaveStyle({ maxWidth: '480px' });
  });
});
