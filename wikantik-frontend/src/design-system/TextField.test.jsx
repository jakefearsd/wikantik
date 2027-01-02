import { render, screen, fireEvent } from '@testing-library/react';
import { createRef } from 'react';
import { describe, it, expect, vi } from 'vitest';
import TextField from './TextField';

describe('TextField', () => {
  it('is reachable by label, is a ui-input, and onChange gets the string', () => {
    const onChange = vi.fn();
    render(<TextField label="Title" value="a" onChange={onChange} />);
    const input = screen.getByLabelText('Title');
    expect(input).toHaveClass('ui-input');
    expect(input).toHaveValue('a');
    fireEvent.change(input, { target: { value: 'ab' } });
    expect(onChange).toHaveBeenCalledWith('ab');
  });
  it('error and hint are in the description, aria-invalid is true', () => {
    render(<TextField label="Title" hint="Short" error="Too long" value="" onChange={() => {}} />);
    const input = screen.getByLabelText('Title');
    expect(input).toHaveAttribute('aria-invalid', 'true');
    expect(input).toHaveAccessibleDescription('Short Too long');
  });
  it('supports type and ref', () => {
    const ref = createRef();
    render(<TextField label="Secret" type="password" value="" onChange={() => {}} ref={ref} />);
    expect(screen.getByLabelText('Secret')).toHaveAttribute('type', 'password');
    expect(ref.current).toBe(screen.getByLabelText('Secret'));
  });
  it('hideLabel and required work', () => {
    render(<TextField label="Q" hideLabel required value="" onChange={() => {}} />);
    expect(screen.getByLabelText(/Q/)).toBeRequired();
  });
  it('adds a className to ui-input, and a caller cannot detach the label or description', () => {
    render(<TextField label="Title" hint="Short" className="extra" id="mine" aria-describedby="elsewhere" value=""
      onChange={() => {}} />);
    const input = screen.getByLabelText('Title');
    expect(input).toHaveClass('ui-input', 'extra');
    expect(input).toHaveAccessibleDescription('Short');
  });
  it('takes an id for its input, and the label stays tied to it', () => {
    render(<TextField label="Login" id="signin-login" value="" onChange={() => {}} />);
    expect(screen.getByLabelText('Login')).toHaveAttribute('id', 'signin-login');
  });
  it('invalid marks the box invalid when its error is shown elsewhere', () => {
    render(<TextField label="Name" invalid value="" onChange={() => {}} />);
    expect(screen.getByLabelText('Name')).toHaveAttribute('aria-invalid', 'true');
  });
});
