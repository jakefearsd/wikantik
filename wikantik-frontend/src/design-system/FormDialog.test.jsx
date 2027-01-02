import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent, within } from '@testing-library/react';
import FormDialog from './FormDialog';

// SimpleAgilityDesignSystem SDS-13: a form that creates or edits a thing with several fields opens in a dialog.
describe('FormDialog', () => {
  it('is a dialog named by its title, holding the form', () => {
    render(<FormDialog title="New team" onClose={() => {}}><form aria-label="New team"><input aria-label="Name" /></form></FormDialog>);
    const dialog = screen.getByRole('dialog', { name: 'New team' });
    expect(within(dialog).getByRole('heading', { level: 2, name: 'New team' })).toBeInTheDocument();
    expect(within(dialog).getByLabelText('Name')).toBeInTheDocument();
  });

  it('is styled by classes of the system, not by ones a product owns', () => {
    render(<FormDialog title="New team" onClose={() => {}}><p>form</p></FormDialog>);
    expect(screen.getByRole('dialog')).toHaveClass('ui-form-dialog');
    expect(screen.getByRole('heading', { level: 2 }).className).toBe('ui-form-title');
  });

  it('asks to close on Escape, and leaves closing to its owner', () => {
    const onClose = vi.fn();
    render(<FormDialog title="New team" onClose={onClose}><p>form</p></FormDialog>);
    fireEvent(screen.getByRole('dialog'), new Event('cancel', { cancelable: true }));
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });
});
