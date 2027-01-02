import { render, screen, fireEvent } from '@testing-library/react';
import { describe, it, expect, vi } from 'vitest';
import NumberField, { parseNumber } from './NumberField';

const limits = { min: 0, max: 999.5, step: 0.5 };

function setup(props = {}) {
  const onChange = vi.fn();
  render(<NumberField label="Points" value={null} onChange={onChange} {...limits} {...props} />);
  return { onChange, input: screen.getByLabelText('Points') };
}
const type = (input, text) => fireEvent.change(input, { target: { value: text } });

describe('NumberField', () => {
  it.each([
    ['abc', 'Enter a number.'],
    ['2,5', 'Enter a number.'],
    ['-1', 'Must be between 0 and 999.5.'],
    ['1000', 'Must be between 0 and 999.5.'],
    ['0.3', 'Use steps of 0.5.'],
  ])('typing %s shows %s and calls nothing', (text, message) => {
    const { onChange, input } = setup();
    type(input, text);
    expect(onChange).not.toHaveBeenCalled();
    expect(screen.getByRole('alert')).toHaveTextContent(message);
    expect(input).toHaveAttribute('aria-invalid', 'true');
    expect(input).toHaveAccessibleDescription(message);
  });
  it.each([['0', 0], ['0.5', 0.5], ['999.5', 999.5]])('typing %s calls onChange(%s)', (text, num) => {
    const { onChange, input } = setup();
    type(input, text);
    expect(onChange).toHaveBeenCalledWith(num);
    expect(screen.queryByRole('alert')).toBeNull();
  });
  it('clearing calls onChange(null)', () => {
    const { onChange, input } = setup({ value: 3 });
    expect(input).toHaveValue('3');
    type(input, '');
    expect(onChange).toHaveBeenCalledWith(null);
  });
  it('a valid entry after an invalid one clears the error', () => {
    const { input } = setup();
    type(input, 'abc');
    type(input, '2');
    expect(screen.queryByRole('alert')).toBeNull();
  });
  it('shows an external error and a hint when the entry is fine', () => {
    setup({ error: 'Required', hint: 'Story points' });
    expect(screen.getByLabelText('Points')).toHaveAccessibleDescription('Story points Required');
  });
  it('follows a changed value prop', () => {
    const onChange = vi.fn();
    const { rerender } = render(<NumberField label="Points" value={1} onChange={onChange} />);
    rerender(<NumberField label="Points" value={5} onChange={onChange} />);
    expect(screen.getByLabelText('Points')).toHaveValue('5');
    rerender(<NumberField label="Points" value={null} onChange={onChange} />);
    expect(screen.getByLabelText('Points')).toHaveValue('');
  });
  it('without limits any finite number is valid', () => {
    const onChange = vi.fn();
    render(<NumberField label="N" value={null} onChange={onChange} />);
    type(screen.getByLabelText('N'), '-7');
    expect(onChange).toHaveBeenCalledWith(-7);
  });
  it('step null accepts any finite number, and a caller cannot detach the label', () => {
    const onChange = vi.fn();
    render(<NumberField label="N" hint="Points" step={null} id="mine" aria-describedby="elsewhere" value={null}
      onChange={onChange} />);
    const input = screen.getByLabelText('N');
    expect(input).toHaveAccessibleDescription('Points');
    type(input, '1.25');
    expect(onChange).toHaveBeenCalledWith(1.25);
  });
  it('reports through onValidity whether the box holds a usable entry', () => {
    const onValidity = vi.fn();
    const { input } = setup({ onValidity });
    type(input, '2x');
    expect(onValidity).toHaveBeenLastCalledWith(false);
    type(input, '2');
    expect(onValidity).toHaveBeenLastCalledWith(true);
    type(input, '');
    expect(onValidity).toHaveBeenLastCalledWith(true);
    expect(input).not.toHaveAttribute('onvalidity');
  });
});

describe('parseNumber', () => {
  it('returns the value, null for empty, or an error', () => {
    expect(parseNumber('2', limits)).toEqual({ value: 2 });
    expect(parseNumber('  ', limits)).toEqual({ value: null });
    expect(parseNumber('x', limits)).toEqual({ error: 'Enter a number.' });
    expect(parseNumber('Infinity', limits)).toEqual({ error: 'Enter a number.' });
    expect(parseNumber('1000', limits)).toEqual({ error: 'Must be between 0 and 999.5.' });
    expect(parseNumber('0.3', limits)).toEqual({ error: 'Use steps of 0.5.' });
  });
  it('a bound on one side only says so', () => {
    expect(parseNumber('-1', { min: 0 })).toEqual({ error: 'Must be at least 0.' });
    expect(parseNumber('9', { max: 5 })).toEqual({ error: 'Must be at most 5.' });
  });
});
