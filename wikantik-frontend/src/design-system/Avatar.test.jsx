import { render, screen } from '@testing-library/react';
import { describe, it, expect } from 'vitest';
import Avatar from './Avatar';

describe('Avatar', () => {
  it('shows two initials and is labelled with the name', () => {
    render(<Avatar name="Ana Ng" />);
    const el = screen.getByRole('img', { name: 'Ana Ng' });
    expect(el).toHaveTextContent('AN');
    expect(el).toHaveClass('ui-avatar-person', 'ui-avatar-md');
  });
  it('an agent is labelled as one and has the agent class', () => {
    render(<Avatar name="build-agent" kind="agent" size="sm" />);
    const el = screen.getByRole('img', { name: 'build-agent (agent)' });
    expect(el).toHaveClass('ui-avatar-agent', 'ui-avatar-sm');
  });
  it('a one-word name shows one initial', () => {
    render(<Avatar name="ana" />);
    expect(screen.getByRole('img')).toHaveTextContent(/^A$/);
  });
  it('an empty name shows ?', () => {
    render(<Avatar name="" />);
    expect(screen.getByRole('img')).toHaveTextContent('?');
  });
  it('the colour is a callout token and the same for the same name', () => {
    const { container } = render(<><Avatar name="Ana Ng" /><Avatar name="Ana Ng" /></>);
    const [a, b] = container.querySelectorAll('.ui-avatar');
    expect(a.style.getPropertyValue('--avatar-color')).toMatch(/var\(--callout-/);
    expect(a.style.getPropertyValue('--avatar-color')).toBe(b.style.getPropertyValue('--avatar-color'));
  });
  it('an agent with no name is labelled Agent, not undefined', () => {
    render(<Avatar kind="agent" />);
    expect(screen.getByRole('img', { name: 'Agent (agent)' })).toBeInTheDocument();
  });

  it('beside the name it stands for it is decoration: hidden from a screen reader, so the name is read once', () => {
    const { container } = render(<Avatar name="Pat Person" decorative />);
    const avatar = container.querySelector('.ui-avatar');
    expect(avatar).toHaveAttribute('aria-hidden', 'true');
    expect(avatar).not.toHaveAttribute('role');
    expect(avatar).toHaveTextContent('PP');
  });
});
