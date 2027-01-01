import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import ApprovalBanner from './ApprovalBanner';

const AT = '2027-01-04T10:30:00Z';
// The reader's own locale, as the banner formats it.
const DATE = new Date(AT).toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' });
const BASE = { version: 9, at: AT };
const PEOPLE = { by: 'Dana Okafor', item: 'PLAT-3', url: 'https://work.example.com/work/PLAT?item=PLAT-3' };

function renderBanner(approval, props = {}) {
  return render(
    <MemoryRouter>
      <ApprovalBanner approval={approval} pageName="Foo" currentVersion={12} {...props} />
    </MemoryRouter>,
  );
}

const text = () => screen.getByRole('status').textContent;

describe('ApprovalBanner states', () => {
  it.each([
    ['approved', `Approved at version 9 on ${DATE}.`],
    ['changed_since_approval', `Changed since it was approved at version 9 on ${DATE}.`],
    ['built', `Built as approved at version 9 on ${DATE}. This text describes what was built.`],
    ['changed_since_built', `Changed since it was confirmed as built. It was approved at version 9 on ${DATE}.`],
  ])('says %s in plain words, with the version and date', (state, words) => {
    renderBanner({ ...BASE, state });
    expect(text()).toContain(words);
  });

  it.each([
    ['no approval object', undefined],
    ['a draft', { state: 'draft' }],
    ['a state this build does not know', { ...BASE, state: 'mystery' }],
  ])('shows nothing for %s', (_label, approval) => {
    const { container } = renderBanner(approval);
    expect(container).toBeEmptyDOMElement();
  });

  it('marks changed states by icon and class, not by wording colour alone', () => {
    const shape = (state) => {
      const { unmount } = renderBanner({ ...BASE, state });
      const banner = screen.getByRole('status');
      const out = {
        changed: banner.classList.contains('approval-banner-changed'),
        icon: banner.querySelector('svg[aria-hidden="true"] path').getAttribute('d'),
      };
      unmount();
      return out;
    };
    const approved = shape('approved');
    const built = shape('built');
    for (const state of ['changed_since_approval', 'changed_since_built']) {
      const changed = shape(state);
      expect(changed.changed).toBe(true);
      expect(changed.icon).not.toBe(approved.icon);
    }
    expect(approved.changed).toBe(false);
    expect(built.changed).toBe(false);
  });
});

describe('ApprovalBanner and the two kinds of reader', () => {
  it('names nobody to a reader who is sent no people', () => {
    renderBanner({ ...BASE, state: 'approved' });
    expect(text()).not.toMatch(/Approved by|Work item/);
    expect(screen.queryByRole('link')).not.toBeInTheDocument();
  });

  it('gives an editor the approver and a link to the work item', () => {
    renderBanner({ ...BASE, ...PEOPLE, state: 'approved' });
    expect(text()).toContain('Approved by Dana Okafor');
    const link = screen.getByRole('link', { name: 'PLAT-3' });
    expect(link).toHaveAttribute('href', PEOPLE.url);
    expect(link).toHaveAttribute('target', '_blank');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');
  });

  it.each(['javascript:alert(1)', '//evil.example.com', 'ftp://x', undefined])(
    'shows the item as text when the url is %s',
    (url) => {
      renderBanner({ ...BASE, ...PEOPLE, url, state: 'approved' });
      expect(text()).toContain('PLAT-3');
      expect(screen.queryByRole('link')).not.toBeInTheDocument();
    },
  );

  it('shows the name alone when there is no item', () => {
    renderBanner({ ...BASE, by: 'Dana Okafor', url: PEOPLE.url, state: 'approved' });
    expect(text()).toContain('Approved by Dana Okafor');
    expect(text()).not.toContain('Work item');
    expect(screen.queryByRole('link')).not.toBeInTheDocument();
  });
});

describe('ApprovalBanner changed states', () => {
  it.each(['changed_since_approval', 'changed_since_built'])(
    '%s links the diff from the approved to the current version and names what changed',
    (state) => {
      renderBanner({ ...BASE, state, changed: ['DPA-14', 'DPA-20'] });
      expect(screen.getByRole('link', { name: 'Show changes since version 9' }))
        .toHaveAttribute('href', '/diff/Foo?from=9&to=12');
      expect(text()).toContain('Changed requirements: DPA-14, DPA-20');
    },
  );

  it('lists no requirements when the list is empty, and still links the diff', () => {
    renderBanner({ ...BASE, state: 'changed_since_approval', changed: [] });
    expect(screen.getByRole('link', { name: 'Show changes since version 9' })).toBeInTheDocument();
    expect(text()).not.toContain('Changed requirements');
  });

  it('leaves out the diff and the list when the approved text is unavailable (DPA-22)', () => {
    renderBanner({ ...BASE, state: 'changed_since_approval' });
    expect(screen.queryByRole('link')).not.toBeInTheDocument();
    expect(text()).not.toContain('Changed requirements');
  });

  it('offers no diff in an unchanged state', () => {
    renderBanner({ ...BASE, state: 'approved', changed: [] });
    expect(screen.queryByRole('link')).not.toBeInTheDocument();
  });

  it('encodes the page name in the diff link', () => {
    renderBanner({ ...BASE, state: 'changed_since_approval', changed: [] }, { pageName: 'A?b' });
    expect(screen.getByRole('link')).toHaveAttribute('href', '/diff/A%3Fb?from=9&to=12');
  });
});

describe('ApprovalBanner and the way to the decision (DPA-52)', () => {
  it.each(['changed_since_approval', 'changed_since_built'])(
    '%s names the work item link for the act',
    (state) => {
      renderBanner({ ...BASE, ...PEOPLE, state });
      const link = screen.getByRole('link', { name: 'Decide on PLAT-3' });
      expect(link).toHaveAttribute('href', PEOPLE.url);
      expect(link).toHaveAttribute('target', '_blank');
      expect(link).toHaveAttribute('rel', 'noopener noreferrer');
      expect(text()).not.toContain('Work item');
    },
  );

  it.each(['approved', 'built'])('%s keeps the plain work item link', (state) => {
    renderBanner({ ...BASE, ...PEOPLE, state });
    expect(text()).toContain('Work item PLAT-3');
    expect(screen.getByRole('link', { name: 'PLAT-3' })).toHaveAttribute('href', PEOPLE.url);
    expect(text()).not.toContain('Decide on');
  });

  it('offers no decision to a reader who is sent no work item', () => {
    renderBanner({ ...BASE, state: 'changed_since_approval', changed: [] });
    expect(text()).not.toContain('Decide on');
    expect(screen.getAllByRole('link')).toHaveLength(1); // the diff
  });

  it.each(['javascript:alert(1)', undefined])(
    'names the item as text on a changed page when the url is %s',
    (url) => {
      renderBanner({ ...BASE, ...PEOPLE, url, state: 'changed_since_approval' });
      expect(text()).toContain('Work item PLAT-3');
      expect(text()).not.toContain('Decide on');
      expect(screen.queryByRole('link')).not.toBeInTheDocument();
    },
  );
});

describe('approval banner styles', () => {
  const read = (file) => readFileSync(resolve(process.cwd(), 'src/styles', file), 'utf8');
  const rules = [...read('article.css').matchAll(/(\.approval-banner[^{}]*)\{([^}]*)\}/g)];
  const all = rules.map((m) => m[2]).join('\n');

  it('uses declared tokens and no colour literals', () => {
    expect(rules.length).toBeGreaterThan(0);
    expect(all).not.toMatch(/#[0-9a-fA-F]{3,8}\b|rgba?\(|hsla?\(/);
    const declared = new Set([...read('globals.css').matchAll(/(--[\w-]+)\s*:/g)].map((m) => m[1]));
    for (const [, token] of all.matchAll(/var\((--[\w-]+)/g)) expect(declared).toContain(token);
  });

  it('wraps rather than overflows on a narrow screen', () => {
    expect(all).toContain('overflow-wrap: anywhere');
    expect(all).toContain('flex-wrap: wrap');
    expect(all).toContain('min-width: 0');
  });
});
