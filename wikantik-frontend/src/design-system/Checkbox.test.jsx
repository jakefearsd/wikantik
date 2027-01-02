import { render, screen, fireEvent } from '@testing-library/react';
import { describe, it, expect, vi } from 'vitest';
import Checkbox from './Checkbox';

describe('Checkbox', () => {
  it('is reachable by label and onChange gets the boolean', () => {
    const onChange = vi.fn();
    render(<Checkbox label="Done" checked={false} onChange={onChange} />);
    fireEvent.click(screen.getByLabelText('Done'));
    expect(onChange).toHaveBeenCalledWith(true);
  });
  it('reflects checked and reports false when unticked', () => {
    const onChange = vi.fn();
    render(<Checkbox label="Done" checked onChange={onChange} />);
    expect(screen.getByLabelText('Done')).toBeChecked();
    fireEvent.click(screen.getByLabelText('Done'));
    expect(onChange).toHaveBeenCalledWith(false);
  });
  it('hint is in the description; disabled disables', () => {
    render(<Checkbox label="Done" hint="Closes the item" checked={false} onChange={() => {}} disabled />);
    const box = screen.getByLabelText('Done');
    expect(box).toHaveAccessibleDescription('Closes the item');
    expect(box).toBeDisabled();
  });
  it('can hide its label from sight, still naming the box', () => {
    render(<Checkbox label="Select OPS-1" hideLabel checked={false} onChange={() => {}} />);
    expect(screen.getByRole('checkbox', { name: 'Select OPS-1' })).toBeInTheDocument();
    expect(screen.getByText('Select OPS-1')).toHaveClass('sr-only');
  });
  it('with onShiftChange, a Shift-click goes there instead of onChange (range selection)', () => {
    const onChange = vi.fn();
    const onShiftChange = vi.fn();
    render(<Checkbox label="Done" checked={false} onChange={onChange} onShiftChange={onShiftChange} />);
    fireEvent.click(screen.getByLabelText('Done'), { shiftKey: true });
    expect(onShiftChange).toHaveBeenCalledWith(true);
    expect(onChange).not.toHaveBeenCalled();
    fireEvent.click(screen.getByLabelText('Done'));
    expect(onChange).toHaveBeenCalledWith(true);
    expect(onShiftChange).toHaveBeenCalledTimes(1);
  });
  it('without onShiftChange, a Shift-click is a plain change', () => {
    const onChange = vi.fn();
    render(<Checkbox label="Done" checked={false} onChange={onChange} />);
    fireEvent.click(screen.getByLabelText('Done'), { shiftKey: true });
    expect(onChange).toHaveBeenCalledWith(true);
  });
});
