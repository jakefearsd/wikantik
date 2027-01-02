import { render, screen } from '@testing-library/react';
import { describe, it, expect } from 'vitest';
import Field from './Field';

describe('Field', () => {
  it('labels the control and passes id and aria props', () => {
    render(<Field label="Name">{(p) => <input {...p} />}</Field>);
    const input = screen.getByLabelText('Name');
    expect(input).toHaveAttribute('aria-invalid', 'false');
    expect(input).not.toHaveAttribute('aria-describedby');
  });
  it('hint is in the description', () => {
    render(<Field label="Name" hint="As on the badge">{(p) => <input {...p} />}</Field>);
    expect(screen.getByLabelText('Name')).toHaveAccessibleDescription('As on the badge');
  });
  it('error is an alert, in the description, and invalid', () => {
    render(<Field label="Name" hint="Hint" error="Required">{(p) => <input {...p} />}</Field>);
    const input = screen.getByLabelText('Name');
    expect(input).toHaveAttribute('aria-invalid', 'true');
    expect(input).toHaveAccessibleDescription('Hint Required');
    expect(screen.getByRole('alert')).toHaveTextContent('Required');
  });
  it('marks required', () => {
    render(<Field label="Name" required>{(p) => <input {...p} />}</Field>);
    expect(screen.getByText('*')).toBeInTheDocument();
  });
  it('hideLabel keeps the label for screen readers only', () => {
    render(<Field label="Name" hideLabel>{(p) => <input {...p} />}</Field>);
    expect(screen.getByText('Name')).toHaveClass('sr-only');
    expect(screen.getByLabelText('Name')).toBeInTheDocument();
  });
  it('uses a given id', () => {
    render(<Field label="Name" id="given">{(p) => <input {...p} />}</Field>);
    expect(screen.getByLabelText('Name')).toHaveAttribute('id', 'given');
  });
});
