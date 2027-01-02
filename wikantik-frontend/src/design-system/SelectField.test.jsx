import { render, screen, fireEvent } from '@testing-library/react';
import { describe, it, expect, vi } from 'vitest';
import SelectField from './SelectField';

const OPTIONS = [{ value: 'a', label: 'Platform' }, { value: 'b', label: 'Growth' }];

describe('SelectField', () => {
  it('is a native select reachable by its label; onChange gets the chosen value', () => {
    const onChange = vi.fn();
    render(<SelectField label="Team" value="a" onChange={onChange} options={OPTIONS} />);
    const select = screen.getByLabelText('Team');
    expect(select.tagName).toBe('SELECT');
    expect(select).toHaveClass('ui-select');
    expect(select).toHaveValue('a');
    fireEvent.change(select, { target: { value: 'b' } });
    expect(onChange).toHaveBeenCalledWith('b');
  });
  it('the label comes before the select in its Field, so it sits above it', () => {
    const { container } = render(<SelectField label="Team" value="" onChange={() => {}} options={OPTIONS} />);
    const field = container.querySelector('.ui-field');
    expect([...field.children].map((c) => c.tagName)).toEqual(['LABEL', 'SELECT']);
  });
  it('error and hint are described, aria-invalid true', () => {
    render(<SelectField label="Team" hint="Who owns it" error="Choose a team" value="" onChange={() => {}} options={OPTIONS} />);
    const select = screen.getByLabelText('Team');
    expect(select).toHaveAttribute('aria-invalid', 'true');
    expect(select).toHaveAccessibleDescription('Who owns it Choose a team');
  });
  it('is not invalid without an error', () => {
    render(<SelectField label="Team" value="" onChange={() => {}} options={OPTIONS} />);
    expect(screen.getByLabelText('Team')).toHaveAttribute('aria-invalid', 'false');
  });
  it('shows the required mark, takes a placeholder, and can be disabled', () => {
    render(<SelectField label="Team" required placeholder="Choose a team" disabled value="" onChange={() => {}} options={OPTIONS} />);
    expect(screen.getByRole('option', { name: 'Choose a team' })).toBeInTheDocument();
    expect(screen.getByLabelText(/Team/)).toBeDisabled();
    expect(document.querySelector('.ui-field-required')).not.toBeNull();
  });
  it('hides the label from sight but keeps it for the select', () => {
    render(<SelectField label="Team" hideLabel value="" onChange={() => {}} options={OPTIONS} />);
    expect(screen.getByText('Team')).toHaveClass('sr-only');
    expect(screen.getByLabelText('Team')).toBeInTheDocument();
  });
  it('a caller cannot detach the label or description', () => {
    render(<SelectField label="Team" hint="Who owns it" id="mine" aria-describedby="elsewhere" value="" onChange={() => {}} options={OPTIONS} />);
    expect(screen.getByLabelText('Team')).toHaveAccessibleDescription('Who owns it');
  });
});
