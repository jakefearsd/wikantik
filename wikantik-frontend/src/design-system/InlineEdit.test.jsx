import { render, screen, fireEvent, waitFor, act } from '@testing-library/react';
import { describe, it, expect, vi } from 'vitest';
import InlineEdit from './InlineEdit';
import { parseNumber } from './NumberField';

function setup(props = {}) {
  const onSave = vi.fn().mockResolvedValue(true);
  const onNavigate = vi.fn();
  const utils = render(<InlineEdit label="Points" value="3" onSave={onSave} onNavigate={onNavigate} {...props} />);
  return { onSave, onNavigate, ...utils };
}
/** The button, whatever value it names ("Edit Points: 3", or "Edit Points" with none). */
const EDIT = /^Edit Points(: |$)/;
const open = () => fireEvent.click(screen.getByRole('button', { name: EDIT }));
const box = () => screen.getByLabelText('Points');

describe('InlineEdit', () => {
  it('rests as a button showing display, else value, else an em dash', () => {
    const { rerender } = setup({ display: '3 pts' });
    expect(screen.getByRole('button', { name: EDIT })).toHaveTextContent('3 pts');
    rerender(<InlineEdit label="Points" value="3" onSave={vi.fn()} />);
    expect(screen.getByRole('button', { name: EDIT })).toHaveTextContent('3');
    rerender(<InlineEdit label="Points" value={null} onSave={vi.fn()} />);
    expect(screen.getByRole('button', { name: EDIT })).toHaveTextContent('\u2014');
  });

  it('names its button with the label and the value it shows, so the visible text is part of the name', () => {
    // WCAG 2.5.3 (axe label-content-name-mismatch): a button labelled "Edit Points" that shows "3" fails.
    const { rerender } = setup({ display: '3 pts' });
    expect(screen.getByRole('button', { name: 'Edit Points: 3 pts' })).toBeInTheDocument();
    rerender(<InlineEdit label="Points" value="3" onSave={vi.fn()} />);
    expect(screen.getByRole('button', { name: 'Edit Points: 3' })).toBeInTheDocument();
    // Nothing set: the dash is no word, and the name is the label alone.
    rerender(<InlineEdit label="Points" value={null} onSave={vi.fn()} />);
    expect(screen.getByRole('button', { name: 'Edit Points' })).toBeInTheDocument();
  });

  it('opens by click with the value selected', () => {
    setup();
    open();
    expect(box()).toHaveValue('3');
    expect(box().selectionStart).toBe(0);
    expect(box().selectionEnd).toBe(1);
    expect(box()).toHaveFocus();
  });

  it('rests as a native button, so Enter and Space open it', () => {
    setup();
    expect(screen.getByRole('button', { name: EDIT }).tagName).toBe('BUTTON');
    expect(screen.getByRole('button', { name: EDIT })).toHaveAttribute('type', 'button');
  });

  it('Enter saves the parsed value, closes and navigates next', async () => {
    const { onSave, onNavigate } = setup({ parse: (t) => parseNumber(t, {}) });
    open();
    fireEvent.change(box(), { target: { value: '5' } });
    fireEvent.keyDown(box(), { key: 'Enter' });
    await waitFor(() => expect(screen.queryByLabelText('Points')).not.toBeInTheDocument());
    expect(onSave).toHaveBeenCalledWith(5, { viaEnter: true });
    expect(onNavigate).toHaveBeenCalledWith('next');
  });

  it('blur saves and does not navigate', async () => {
    const { onSave, onNavigate } = setup();
    open();
    fireEvent.change(box(), { target: { value: '8' } });
    fireEvent.blur(box());
    await waitFor(() => expect(onSave).toHaveBeenCalledWith('8', { viaEnter: false }));
    await waitFor(() => expect(screen.queryByLabelText('Points')).not.toBeInTheDocument());
    expect(onNavigate).not.toHaveBeenCalled();
  });

  it('Escape cancels and calls nothing; a blur reaching the still-mounted input does not save', () => {
    const { onSave, onNavigate } = setup();
    open();
    fireEvent.change(box(), { target: { value: '8' } });
    const input = box();
    // eslint-disable-next-line testing-library/no-unnecessary-act -- both events must land before React re-renders
    act(() => {
      fireEvent.keyDown(input, { key: 'Escape' });
      fireEvent.blur(input);
    });
    expect(screen.queryByLabelText('Points')).not.toBeInTheDocument();
    expect(onSave).not.toHaveBeenCalled();
    expect(onNavigate).not.toHaveBeenCalled();
  });

  it('after a successful Enter save, a blur reaching the still-mounted input does not save again', async () => {
    const { onSave } = setup();
    open();
    fireEvent.change(box(), { target: { value: '9' } });
    const input = box();
    // eslint-disable-next-line testing-library/no-unnecessary-act -- both events must land before React re-renders
    await act(async () => {
      fireEvent.keyDown(input, { key: 'Enter' });
      await new Promise((r) => { setTimeout(r, 0); });
      fireEvent.blur(input);
    });
    expect(onSave).toHaveBeenCalledTimes(1);
  });

  it('Escape while a save is in flight is ignored: the save finishes', async () => {
    let finish;
    const onSave = vi.fn(() => new Promise((r) => { finish = r; }));
    setup({ onSave });
    open();
    fireEvent.change(box(), { target: { value: '9' } });
    fireEvent.keyDown(box(), { key: 'Enter' });
    fireEvent.keyDown(box(), { key: 'Escape' });
    expect(box()).toHaveAttribute('aria-busy', 'true');
    finish('Rejected.');
    expect(await screen.findByRole('alert')).toHaveTextContent('Rejected.');
    expect(onSave).toHaveBeenCalledTimes(1);
  });

  it('Enter on an unchanged value closes without saving and navigates next', () => {
    const { onSave, onNavigate } = setup();
    open();
    fireEvent.keyDown(box(), { key: 'Enter' });
    expect(onSave).not.toHaveBeenCalled();
    expect(screen.queryByLabelText('Points')).not.toBeInTheDocument();
    expect(onNavigate).toHaveBeenCalledWith('next');
  });

  it('with saveSameOnEnter, Enter on an unchanged value saves it; a blur on it still does not', async () => {
    const { onSave, onNavigate } = setup({ saveSameOnEnter: true });
    open();
    fireEvent.blur(box());
    expect(onSave).not.toHaveBeenCalled();
    open();
    fireEvent.keyDown(box(), { key: 'Enter' });
    await waitFor(() => expect(onSave).toHaveBeenCalledWith('3', { viaEnter: true }));
    await waitFor(() => expect(onNavigate).toHaveBeenCalledWith('next'));
  });

  it('tells onSave whether Enter or leaving the box saved it', async () => {
    const { onSave } = setup();
    open();
    fireEvent.change(box(), { target: { value: '8' } });
    fireEvent.blur(box());
    await waitFor(() => expect(onSave).toHaveBeenCalledWith('8', { viaEnter: false }));
  });

  it('blur on an unchanged value closes without saving or navigating', () => {
    const { onSave, onNavigate } = setup();
    open();
    fireEvent.blur(box());
    expect(onSave).not.toHaveBeenCalled();
    expect(onNavigate).not.toHaveBeenCalled();
    expect(screen.queryByLabelText('Points')).not.toBeInTheDocument();
  });

  it('a parse error is shown, tied to the input, and keeps the editor open', () => {
    const { onSave } = setup({ parse: (t) => parseNumber(t, {}) });
    open();
    fireEvent.change(box(), { target: { value: 'abc' } });
    fireEvent.keyDown(box(), { key: 'Enter' });
    expect(screen.getByRole('alert')).toHaveTextContent('Enter a number.');
    expect(box()).toHaveAccessibleDescription('Enter a number.');
    expect(box()).toHaveAttribute('aria-invalid', 'true');
    expect(onSave).not.toHaveBeenCalled();
  });

  it('a string from onSave is shown and the editor stays open', async () => {
    const { onNavigate } = setup({ onSave: vi.fn().mockResolvedValue('Taken.') });
    open();
    fireEvent.change(box(), { target: { value: '9' } });
    fireEvent.keyDown(box(), { key: 'Enter' });
    expect(await screen.findByRole('alert')).toHaveTextContent('Taken.');
    expect(box()).toBeInTheDocument();
    expect(box()).not.toHaveAttribute('aria-busy', 'true');
    expect(onNavigate).not.toHaveBeenCalled();
  });

  it('a rejection shows its message', async () => {
    setup({ onSave: vi.fn().mockRejectedValue(new Error('Server down.')) });
    open();
    fireEvent.change(box(), { target: { value: '9' } });
    fireEvent.keyDown(box(), { key: 'Enter' });
    expect(await screen.findByRole('alert')).toHaveTextContent('Server down.');
    expect(box()).toBeInTheDocument();
  });

  it('while saving the input is busy and read-only, and a blur does not save twice', async () => {
    let finish;
    const onSave = vi.fn(() => new Promise((r) => { finish = r; }));
    setup({ onSave });
    open();
    fireEvent.change(box(), { target: { value: '9' } });
    fireEvent.keyDown(box(), { key: 'Enter' });
    expect(box()).toHaveAttribute('aria-busy', 'true');
    expect(box()).toHaveAttribute('readonly');
    fireEvent.blur(box());
    expect(onSave).toHaveBeenCalledTimes(1);
    finish(true);
    await waitFor(() => expect(screen.queryByLabelText('Points')).not.toBeInTheDocument());
  });

  it('does not touch state or warn when unmounted while saving', async () => {
    const errors = vi.spyOn(console, 'error').mockImplementation(() => {});
    let finish;
    const onSave = vi.fn(() => new Promise((r) => { finish = r; }));
    const { unmount, onNavigate } = setup({ onSave });
    open();
    fireEvent.change(box(), { target: { value: '9' } });
    fireEvent.keyDown(box(), { key: 'Enter' });
    unmount();
    finish('late error');
    await Promise.resolve();
    await Promise.resolve();
    expect(errors).not.toHaveBeenCalled();
    expect(onNavigate).not.toHaveBeenCalled();
    errors.mockRestore();
  });

  it('opens through its ref, focused, as a click would', () => {
    const handle = { current: null };
    render(<InlineEdit ref={handle} label="Points" value="3" onSave={vi.fn()} />);
    act(() => { handle.current.open(); });
    expect(box()).toHaveValue('3');
    expect(box()).toHaveFocus();
  });

  it('after Enter, focus returns to its button unless onNavigate says it moved focus (returns true)', async () => {
    const { onNavigate } = setup();
    open();
    fireEvent.change(box(), { target: { value: '5' } });
    fireEvent.keyDown(box(), { key: 'Enter' });
    await waitFor(() => expect(screen.getByRole('button', { name: EDIT })).toHaveFocus());
    expect(onNavigate).toHaveBeenCalledWith('next');
  });

  it('after Enter, leaves focus alone when onNavigate moved it', async () => {
    setup({ onNavigate: vi.fn(() => true) });
    open();
    fireEvent.keyDown(box(), { key: 'Enter' });
    await waitFor(() => expect(screen.queryByLabelText('Points')).not.toBeInTheDocument());
    expect(screen.getByRole('button', { name: EDIT })).not.toHaveFocus();
  });

  it('with cancelInvalidOnBlur, a blur on a value that does not parse closes without saving', () => {
    const { onSave } = setup({ parse: (t) => parseNumber(t, {}), cancelInvalidOnBlur: true });
    open();
    fireEvent.change(box(), { target: { value: 'abc' } });
    fireEvent.blur(box());
    expect(screen.queryByLabelText('Points')).not.toBeInTheDocument();
    expect(onSave).not.toHaveBeenCalled();
  });

  it('disabled renders plain text and no button', () => {
    setup({ disabled: true, display: '3 pts' });
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
    expect(screen.getByText('3 pts')).toBeInTheDocument();
  });

  it('passes inputMode and width to the input', () => {
    setup({ inputMode: 'decimal', width: 80 });
    open();
    expect(box()).toHaveAttribute('inputmode', 'decimal');
    expect(box()).toHaveStyle({ width: '80px' });
  });
});
