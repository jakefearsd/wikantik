import { describe, it, vi, beforeEach, expect } from 'vitest';
import { screen, fireEvent, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { api } from '../api/client';
import DiffViewer from './DiffViewer';
import { renderWithQueryClient } from '../test/queryClient';

vi.mock('../api/client', () => ({
  api: {
    getHistory: vi.fn(),
    getDiff: vi.fn(),
    getPage: vi.fn(),
  },
}));

function EditProbe() {
  const loc = useLocation();
  return <div data-testid="edit-probe">{JSON.stringify(loc.state)}</div>;
}

function renderDiffViewer(name = 'TestPage', search = '') {
  return renderWithQueryClient(
    <MemoryRouter initialEntries={[`/diff/${name}${search}`]}>
      <Routes>
        <Route path="/diff/:name" element={<DiffViewer />} />
        <Route path="/edit/:name" element={<EditProbe />} />
      </Routes>
    </MemoryRouter>,
  );
}

const VERSIONS = [
  { version: 2, author: 'alice', changeNote: 'fix typo' },
  { version: 1, author: 'bob', changeNote: 'initial' },
];

beforeEach(() => {
  vi.clearAllMocks();
  api.getPage.mockResolvedValue({ permissions: { edit: false } });
});

describe('DiffViewer', () => {
  it('[#5] shows a Spinner (role=status) while loading version history', () => {
    // Never resolves — keeps the component in loading state.
    api.getHistory.mockReturnValue(new Promise(() => {}));
    renderDiffViewer();
    // The Spinner component renders role="status".
    expect(screen.getByRole('status')).toBeInTheDocument();
    // Label accessible text visible.
    expect(screen.getByText('Loading…')).toBeInTheDocument();
  });

  it('[#5] shows a Spinner while loading the diff', async () => {
    api.getHistory.mockResolvedValue({ versions: VERSIONS });
    // Diff never resolves — keeps diff in loading state.
    api.getDiff.mockReturnValue(new Promise(() => {}));
    renderDiffViewer();
    // Wait for history to resolve (spinner for history disappears).
    expect(await screen.findByText('Compare versions: TestPage')).toBeInTheDocument();
    // Now the diff spinner should be visible. findByRole (async) — the
    // diffLoading effect flushes a tick after the heading renders.
    expect(await screen.findByRole('status')).toBeInTheDocument();
  });

  it('shows an error message when history fails to load', async () => {
    api.getHistory.mockRejectedValue(new Error('network error'));
    renderDiffViewer();
    expect(await screen.findByText(/network error/)).toBeInTheDocument();
  });

  it('renders version selectors and diff when history loads successfully', async () => {
    api.getHistory.mockResolvedValue({ versions: VERSIONS });
    api.getDiff.mockResolvedValue({ page: 'TestPage', from: 1, to: 2, format: 'html', diff: '<p>diff content</p>' });
    renderDiffViewer();
    expect(await screen.findByText('Compare versions: TestPage')).toBeInTheDocument();
    expect(await screen.findByText(/diff content/)).toBeInTheDocument();
  });

  it('shows the single-version message when there is only one version', async () => {
    api.getHistory.mockResolvedValue({ versions: [VERSIONS[0]] });
    renderDiffViewer();
    expect(await screen.findByText(/fewer than two versions/i)).toBeInTheDocument();
  });

  it('hides a previously-shown diff once the same version is selected on both sides', async () => {
    api.getHistory.mockResolvedValue({ versions: VERSIONS });
    api.getDiff.mockResolvedValue({ page: 'TestPage', from: 1, to: 2, format: 'html', diff: '<p>diff content</p>' });
    renderDiffViewer();
    expect(await screen.findByText(/diff content/)).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText(/To version/i), { target: { value: '1' } });
    expect(screen.queryByText(/diff content/)).not.toBeInTheDocument();
    expect(screen.getByText(/Select two different versions/i)).toBeInTheDocument();
  });
});

describe('DiffViewer restore link', () => {
  const V3 = [{ version: 3 }, { version: 2 }, { version: 1 }];

  beforeEach(() => {
    api.getHistory.mockResolvedValue({ versions: V3 });
    api.getDiff.mockResolvedValue({ page: 'TestPage', from: 1, to: 3, format: 'html', diff: '<p>d</p>' });
  });

  it('offers Restore of the From version to editors, carrying route state', async () => {
    api.getPage.mockResolvedValue({ permissions: { edit: true } });
    renderDiffViewer();
    const link = await screen.findByText('Restore version 1');
    expect(link).toHaveAttribute('href', '/edit/TestPage');
    fireEvent.click(link);
    expect(JSON.parse((await screen.findByTestId('edit-probe')).textContent)).toEqual({ restoreVersion: 1 });
  });

  it('hides Restore when From is the current version', async () => {
    api.getPage.mockResolvedValue({ permissions: { edit: true } });
    renderDiffViewer();
    await screen.findByText('Restore version 1');
    fireEvent.change(screen.getByLabelText(/From version/i), { target: { value: '3' } });
    expect(screen.queryByTestId('diff-restore')).not.toBeInTheDocument();
  });

  it('never shows Restore without edit permission', async () => {
    api.getPage.mockResolvedValue({ permissions: { edit: false } });
    renderDiffViewer();
    await screen.findByText('Compare versions: TestPage');
    await waitFor(() => expect(api.getPage).toHaveBeenCalled());
    expect(screen.queryByTestId('diff-restore')).not.toBeInTheDocument();
  });

  it('shows no link and warns when the page lookup fails', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    api.getPage.mockRejectedValue(new Error('boom'));
    renderDiffViewer();
    await screen.findByText('Compare versions: TestPage');
    await waitFor(() => expect(warn).toHaveBeenCalled());
    expect(screen.queryByTestId('diff-restore')).not.toBeInTheDocument();
    warn.mockRestore();
  });

  it('D9: a page that does not exist says "Page not found"', async () => {
    api.getHistory.mockRejectedValue(Object.assign(new Error('Page not found: NoSuch'), { status: 404 }));
    api.getPage.mockRejectedValue(Object.assign(new Error('Page not found: NoSuch'), { status: 404 }));
    renderDiffViewer('NoSuch');
    expect(await screen.findByRole('heading', { name: 'Page not found' })).toBeInTheDocument();
  });

  it('diffViewerOptionsCountContributors', async () => {
    api.getHistory.mockResolvedValue({ versions: [
      { version: 2, author: 'Ana', contributors: ['Ana', 'Ben', 'Cy'], changeNote: 'fix' },
      { version: 1, author: 'Dee', changeNote: 'initial' },
    ] });
    api.getDiff.mockResolvedValue({ diff: '<p>x</p>' });
    renderDiffViewer();
    const opts = await screen.findAllByRole('option', { name: 'v2 — Ana +2 (fix)' });
    expect(opts).toHaveLength(2);
    expect(opts[0]).toHaveAttribute('title', 'Ana, Ben, Cy');
    expect(screen.getAllByRole('option', { name: 'v1 — Dee (initial)' })).toHaveLength(2);
  });
});

describe('DiffViewer starting selection from the address', () => {
  const V3 = [{ version: 3 }, { version: 2 }, { version: 1 }];

  beforeEach(() => {
    api.getHistory.mockResolvedValue({ versions: V3 });
    api.getDiff.mockResolvedValue({ diff: '<p>d</p>' });
  });

  const selected = async () => {
    await screen.findByText(/^d$/);
    return [screen.getByLabelText(/From version/i).value, screen.getByLabelText(/To version/i).value];
  };

  it('starts from ?from and ?to', async () => {
    renderDiffViewer('TestPage', '?from=2&to=3');
    expect(await selected()).toEqual(['2', '3']);
    expect(api.getDiff).toHaveBeenCalledWith('TestPage', 2, 3);
    expect(api.getDiff).toHaveBeenCalledTimes(1);
  });

  it('lets the reader change the selection afterwards', async () => {
    renderDiffViewer('TestPage', '?from=2&to=3');
    await selected();
    fireEvent.change(screen.getByLabelText(/From version/i), { target: { value: '1' } });
    expect(screen.getByLabelText(/From version/i).value).toBe('1');
    expect(screen.getByLabelText(/To version/i).value).toBe('3');
  });

  it.each(['?from=99&to=abc', '?from=&to=0', ''])('falls back to oldest and newest for "%s"', async (search) => {
    renderDiffViewer('TestPage', search);
    expect(await selected()).toEqual(['1', '3']);
  });
});

describe('DiffViewer and the way to the decision (DPA-52)', () => {
  const V3 = [{ version: 3 }, { version: 2 }, { version: 1 }];
  const URL = 'https://work.example.com/work/PLAT?item=PLAT-3';
  const APPROVAL = { state: 'changed_since_approval', version: 2, at: '2027-01-04T10:30:00Z', changed: [] };
  const PEOPLE = { by: 'Dana Okafor', item: 'PLAT-3', url: URL };
  const decision = () => screen.queryByRole('link', { name: 'Decide on PLAT-3' });
  const shown = async () => {
    await screen.findByText(/^d$/);
    await waitFor(() => expect(api.getPage).toHaveBeenCalled());
  };

  beforeEach(() => {
    api.getHistory.mockResolvedValue({ versions: V3 });
    api.getDiff.mockResolvedValue({ diff: '<p>d</p>' });
  });

  it.each(['changed_since_approval', 'changed_since_built'])(
    'links the decision above the diff from the approved version of a %s page',
    async (state) => {
      api.getPage.mockResolvedValue({ permissions: { edit: true }, approval: { ...APPROVAL, ...PEOPLE, state } });
      renderDiffViewer('TestPage', '?from=2&to=3');
      const link = await screen.findByRole('link', { name: 'Decide on PLAT-3' });
      expect(link).toHaveAttribute('href', URL);
      expect(link).toHaveAttribute('target', '_blank');
      expect(link).toHaveAttribute('rel', 'noopener noreferrer');
      const diff = await screen.findByTestId('diff-html');
      expect(link.compareDocumentPosition(diff) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
      expect(screen.getByTestId('diff-decision').textContent)
        .toContain('These are the changes since the approved version 2.');
    },
  );

  it('shows it only while From is the approved version', async () => {
    api.getPage.mockResolvedValue({ permissions: { edit: true }, approval: { ...APPROVAL, ...PEOPLE } });
    renderDiffViewer('TestPage', '?from=2&to=3');
    await screen.findByRole('link', { name: 'Decide on PLAT-3' });
    fireEvent.change(screen.getByLabelText(/From version/i), { target: { value: '1' } });
    expect(decision()).not.toBeInTheDocument();
  });

  it('shows none to a reader who is sent no work item', async () => {
    api.getPage.mockResolvedValue({ permissions: { edit: false }, approval: APPROVAL });
    renderDiffViewer('TestPage', '?from=2&to=3');
    await shown();
    expect(screen.queryByTestId('diff-decision')).not.toBeInTheDocument();
  });

  it.each([
    ['an approved page', { ...APPROVAL, ...PEOPLE, state: 'approved' }],
    ['a page without an approval', undefined],
    ['an address that is not http(s)', { ...APPROVAL, ...PEOPLE, url: 'javascript:alert(1)' }],
  ])('shows none for %s', async (_label, approval) => {
    api.getPage.mockResolvedValue({ permissions: { edit: true }, approval });
    renderDiffViewer('TestPage', '?from=2&to=3');
    await shown();
    expect(screen.queryByTestId('diff-decision')).not.toBeInTheDocument();
  });
});
