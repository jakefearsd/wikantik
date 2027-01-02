// Select.test.jsx
import { render, screen, fireEvent } from '@testing-library/react';
import { describe, it, expect, vi } from 'vitest';
import Select from './Select';
import Field from './Field';

describe('Select', () => {
  it('renders options and fires onChange with the chosen value', () => {
    const onChange = vi.fn();
    render(
      <Select
        value="a"
        ariaLabel="pick"
        options={[{ value: 'a', label: 'A' }, { value: 'b', label: 'B' }]}
        onChange={onChange}
      />,
    );
    fireEvent.change(screen.getByLabelText('pick'), { target: { value: 'b' } });
    expect(onChange).toHaveBeenCalledWith('b');
  });

  it('supports plain string options', () => {
    render(<Select value="" ariaLabel="s" options={['x', 'y']} onChange={() => {}} />);
    expect(screen.getByRole('option', { name: 'x' })).toBeInTheDocument();
  });

  it('renders a placeholder option when given', () => {
    render(<Select value="" ariaLabel="s" placeholder="Choose…" options={['x']} onChange={() => {}} />);
    expect(screen.getByRole('option', { name: 'Choose…' })).toBeInTheDocument();
  });

  it('passes aria-describedby and aria-invalid to the select', () => {
    render(<Select value="" ariaLabel="s" options={['x']} onChange={() => {}} aria-describedby="why" aria-invalid />);
    const select = screen.getByLabelText('s');
    expect(select).toHaveAttribute('aria-describedby', 'why');
    expect(select).toHaveAttribute('aria-invalid', 'true');
  });

  it('has no aria-describedby or aria-invalid when none is given', () => {
    render(<Select value="" ariaLabel="s" options={['x']} onChange={() => {}} />);
    expect(screen.getByLabelText('s')).not.toHaveAttribute('aria-describedby');
    expect(screen.getByLabelText('s')).not.toHaveAttribute('aria-invalid');
  });

  it('inside a Field, the hint and the error describe it and it is invalid with an error', () => {
    render(
      <Field label="Team" hint="Who owns it" error="Choose a team">
        {(p) => <Select {...p} value="" options={['x']} onChange={() => {}} />}
      </Field>,
    );
    const select = screen.getByLabelText('Team');
    expect(select).toHaveAttribute('aria-invalid', 'true');
    expect(select).toHaveAccessibleDescription('Who owns it Choose a team');
  });
});
