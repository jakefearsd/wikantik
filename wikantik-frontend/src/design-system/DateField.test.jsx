import { render, screen, fireEvent } from '@testing-library/react';
import { describe, it, expect, vi } from 'vitest';
import DateField from './DateField';

describe('DateField', () => {
  it('is a native date input reachable by label; onChange gets yyyy-mm-dd or empty', () => {
    const onChange = vi.fn();
    render(<DateField label="Start" value="2026-12-01" onChange={onChange} min="2026-01-01" max="2027-01-01" />);
    const input = screen.getByLabelText('Start');
    expect(input).toHaveAttribute('type', 'date');
    expect(input).toHaveClass('ui-input');
    expect(input).toHaveAttribute('min', '2026-01-01');
    expect(input).toHaveAttribute('max', '2027-01-01');
    expect(input).toHaveValue('2026-12-01');
    fireEvent.change(input, { target: { value: '2026-12-02' } });
    expect(onChange).toHaveBeenCalledWith('2026-12-02');
    fireEvent.change(input, { target: { value: '' } });
    expect(onChange).toHaveBeenCalledWith('');
  });
  it('error and hint are described, aria-invalid true', () => {
    render(<DateField label="Start" hint="First day" error="Too early" value="" onChange={() => {}} />);
    const input = screen.getByLabelText('Start');
    expect(input).toHaveAttribute('aria-invalid', 'true');
    expect(input).toHaveAccessibleDescription('First day Too early');
  });
  it('a caller cannot detach the label or description', () => {
    render(<DateField label="Start" hint="First day" id="mine" aria-describedby="elsewhere" value="" onChange={() => {}} />);
    expect(screen.getByLabelText('Start')).toHaveAccessibleDescription('First day');
  });
});
