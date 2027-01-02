import { render, screen, fireEvent } from '@testing-library/react';
import { createRef } from 'react';
import { describe, it, expect, vi } from 'vitest';
import TextArea from './TextArea';

describe('TextArea', () => {
  it('is reachable by label with 4 rows by default, and onChange gets the string', () => {
    const onChange = vi.fn();
    render(<TextArea label="Notes" value="" onChange={onChange} />);
    const area = screen.getByLabelText('Notes');
    expect(area).toHaveClass('ui-input');
    expect(area).toHaveAttribute('rows', '4');
    fireEvent.change(area, { target: { value: 'hi' } });
    expect(onChange).toHaveBeenCalledWith('hi');
  });
  it('error and hint are described, aria-invalid true', () => {
    render(<TextArea label="Notes" hint="Markdown" error="Empty" value="" onChange={() => {}} rows={2} />);
    const area = screen.getByLabelText('Notes');
    expect(area).toHaveAttribute('aria-invalid', 'true');
    expect(area).toHaveAccessibleDescription('Markdown Empty');
    expect(area).toHaveAttribute('rows', '2');
  });
  it('forwards ref', () => {
    const ref = createRef();
    render(<TextArea label="Notes" value="" onChange={() => {}} ref={ref} />);
    expect(ref.current).toBe(screen.getByLabelText('Notes'));
  });
  it('adds a className to ui-input, and a caller cannot detach the label or description', () => {
    render(<TextArea label="Notes" hint="Markdown" className="extra" id="mine" aria-describedby="elsewhere" value=""
      onChange={() => {}} />);
    const area = screen.getByLabelText('Notes');
    expect(area).toHaveClass('ui-input', 'extra');
    expect(area).toHaveAccessibleDescription('Markdown');
  });
});
