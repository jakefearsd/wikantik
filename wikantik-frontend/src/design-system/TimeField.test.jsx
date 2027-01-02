import { render, screen, fireEvent } from '@testing-library/react';
import { describe, it, expect, vi } from 'vitest';
import TimeField from './TimeField';

describe('TimeField', () => {
  it('is a native time input reachable by label; onChange gets HH:mm or empty', () => {
    const onChange = vi.fn();
    render(<TimeField label="Starts" value="09:30" onChange={onChange} min="08:00" max="18:00" step={900} />);
    const input = screen.getByLabelText('Starts');
    expect(input).toHaveAttribute('type', 'time');
    expect(input).toHaveClass('ui-input');
    expect(input).toHaveAttribute('min', '08:00');
    expect(input).toHaveAttribute('max', '18:00');
    expect(input).toHaveAttribute('step', '900');
    expect(input).toHaveValue('09:30');
    fireEvent.change(input, { target: { value: '10:45' } });
    expect(onChange).toHaveBeenCalledWith('10:45');
    fireEvent.change(input, { target: { value: '' } });
    expect(onChange).toHaveBeenCalledWith('');
  });
  it('has no min, max or step unless given', () => {
    render(<TimeField label="Starts" value="" onChange={() => {}} />);
    const input = screen.getByLabelText('Starts');
    expect(input).not.toHaveAttribute('min');
    expect(input).not.toHaveAttribute('max');
    expect(input).not.toHaveAttribute('step');
  });
  it('error and hint are described, aria-invalid true', () => {
    render(<TimeField label="Starts" hint="Local time" error="Too early" value="" onChange={() => {}} />);
    const input = screen.getByLabelText('Starts');
    expect(input).toHaveAttribute('aria-invalid', 'true');
    expect(input).toHaveAccessibleDescription('Local time Too early');
  });
  it('a caller cannot detach the label or description', () => {
    render(<TimeField label="Starts" hint="Local time" id="mine" aria-describedby="elsewhere" value="" onChange={() => {}} />);
    expect(screen.getByLabelText('Starts')).toHaveAccessibleDescription('Local time');
  });
});
