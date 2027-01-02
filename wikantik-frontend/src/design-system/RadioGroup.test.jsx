import { render, screen, fireEvent } from '@testing-library/react';
import { describe, it, expect, vi } from 'vitest';
import RadioGroup from './RadioGroup';

const options = [
  { value: 'a', label: 'Alpha', hint: 'First' },
  { value: 'b', label: 'Beta' },
];

describe('RadioGroup', () => {
  it('renders a labelled group of radios with the value checked', () => {
    render(<RadioGroup legend="Letter" name="l" value="b" onChange={() => {}} options={options} />);
    expect(screen.getByRole('group', { name: 'Letter' })).toBeInTheDocument();
    expect(screen.getByLabelText('Beta')).toBeChecked();
    expect(screen.getByLabelText('Alpha')).not.toBeChecked();
    expect(screen.getByLabelText('Alpha')).toHaveAttribute('name', 'l');
  });
  it('onChange gets the option value', () => {
    const onChange = vi.fn();
    render(<RadioGroup legend="Letter" name="l" value="b" onChange={onChange} options={options} />);
    fireEvent.click(screen.getByLabelText('Alpha'));
    expect(onChange).toHaveBeenCalledWith('a');
  });
  it('hint is in the description', () => {
    render(<RadioGroup legend="Letter" name="l" value="b" onChange={() => {}} options={options} />);
    expect(screen.getByLabelText('Alpha')).toHaveAccessibleDescription('First');
  });
  it('disabled disables the whole group', () => {
    render(<RadioGroup legend="Letter" name="l" value="b" disabled onChange={() => {}} options={options} />);
    expect(screen.getByLabelText('Alpha')).toBeDisabled();
    expect(screen.getByRole('group', { name: 'Letter' })).toBeDisabled();
  });
});
