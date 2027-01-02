import { render, screen, fireEvent } from '@testing-library/react';
import { createRef } from 'react';
import { describe, it, expect, vi } from 'vitest';
import Button from './Button';

describe('Button', () => {
  it.each([
    ['primary', 'btn btn-primary'],
    ['default', 'btn btn-secondary'],
    ['subtle', 'btn btn-ghost'],
    ['danger', 'btn btn-danger'],
    ['danger-outline', 'btn btn-danger-outline'],
  ])('variant %s has classes %s', (variant, classes) => {
    render(<Button variant={variant}>Go</Button>);
    classes.split(' ').forEach((c) => expect(screen.getByRole('button', { name: 'Go' })).toHaveClass(c));
  });
  it('defaults to the default variant, md size and type button', () => {
    render(<Button>Go</Button>);
    const b = screen.getByRole('button');
    expect(b).toHaveClass('btn-secondary');
    expect(b).not.toHaveClass('btn-sm');
    expect(b).toHaveAttribute('type', 'button');
  });
  it('size sm adds btn-sm', () => {
    render(<Button size="sm">Go</Button>);
    expect(screen.getByRole('button')).toHaveClass('btn-sm');
  });
  it('loading disables it and marks it busy, and click does nothing', () => {
    const onClick = vi.fn();
    render(<Button loading onClick={onClick}>Go</Button>);
    const b = screen.getByRole('button');
    expect(b).toBeDisabled();
    expect(b).toHaveAttribute('aria-busy', 'true');
    fireEvent.click(b);
    expect(onClick).not.toHaveBeenCalled();
  });
  it('is not busy by default and calls onClick', () => {
    const onClick = vi.fn();
    render(<Button onClick={onClick} className="extra">Go</Button>);
    const b = screen.getByRole('button');
    expect(b).not.toHaveAttribute('aria-busy');
    expect(b).toHaveClass('extra');
    fireEvent.click(b);
    expect(onClick).toHaveBeenCalled();
  });
  it('forwards ref', () => {
    const ref = createRef();
    render(<Button ref={ref}>Go</Button>);
    expect(ref.current).toBe(screen.getByRole('button'));
  });
});
