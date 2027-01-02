import { describe, it, expect } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import PageHeader from './PageHeader';

const show = (ui) => render(ui);
// The system has no router of its own: a page hands in its links, here plain ones.
const link = (to, label) => <a key={to} href={to}>{label}</a>;

// SimpleAgilityDesignSystem SDS-22: a page starts with where you are, what it is, and what you can do.
describe('PageHeader', () => {
  it('shows the title as the one heading of the page', () => {
    show(<PageHeader title="Teams" />);
    expect(screen.getByRole('heading', { level: 1, name: 'Teams' })).toBeInTheDocument();
  });

  it('styles the title by a class of the system, not by one a product owns', () => {
    show(<PageHeader title="Teams" />);
    expect(screen.getByRole('heading', { level: 1 }).className).toBe('ui-page-title');
  });

  it('lists the places above the page as links, in order, in a navigation called Breadcrumb', () => {
    show(<PageHeader crumbs={[link('/work/teams', 'Teams'), link('/work/teams/7', 'Core')]} title="PLAT Platform" />);
    const links = within(screen.getByRole('navigation', { name: 'Breadcrumb' })).getAllByRole('link');
    expect(links.map((a) => [a.textContent, a.getAttribute('href')])).toEqual([['Teams', '/work/teams'], ['Core', '/work/teams/7']]);
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent(/^PLAT Platform$/);
  });

  it('has no breadcrumb for a page with nothing above it, and skips an empty crumb', () => {
    show(<PageHeader crumbs={[null, false]} title="Find work" />);
    expect(screen.queryByRole('navigation', { name: 'Breadcrumb' })).toBeNull();
  });

  it('puts the acts of the page beside the title, outside the heading', () => {
    show(<PageHeader title="Teams" actions={<button type="button">New team</button>} />);
    const act = screen.getByRole('button', { name: 'New team' });
    expect(act.closest('.ui-page-actions')).not.toBeNull();
    expect(screen.getByRole('heading', { level: 1 })).not.toContainElement(act);
  });

  it('draws the separator, so a crumb holds no character that is read out', () => {
    show(<PageHeader crumbs={[link('/a', 'A'), link('/b', 'B')]} title="C" />);
    expect(screen.getByRole('navigation', { name: 'Breadcrumb' }).textContent).toBe('AB');
  });

  it('gives the heading an id when titleId is given, so a page can point aria-labelledby at it', () => {
    show(<><PageHeader title="Teams" titleId="teams-title" /><section aria-labelledby="teams-title" /></>);
    expect(screen.getByRole('heading', { level: 1 })).toHaveAttribute('id', 'teams-title');
    expect(screen.getByRole('region', { name: 'Teams' })).toBeInTheDocument();
  });

  it('puts no id on the heading when titleId is not given', () => {
    show(<PageHeader title="Teams" />);
    expect(screen.getByRole('heading', { level: 1 })).not.toHaveAttribute('id');
  });
});
