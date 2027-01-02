import { describe, it, expect, vi, beforeEach } from 'vitest';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { Link, MemoryRouter, Route, Routes } from 'react-router-dom';
import App from '../App';
import { useAuth } from '../hooks/useAuth';
import { useCapabilities } from '../hooks/useCapabilities';
import { useToast } from '../hooks/useToast';
import { useToolScope } from './ToolScope';

vi.mock('../hooks/useAuth', () => ({ useAuth: vi.fn() }));
vi.mock('../hooks/useCapabilities', () => ({ useCapabilities: vi.fn() }));
vi.mock('../components/Sidebar', () => ({ default: () => <div data-testid="sidebar" /> }));

function Screen() {
  const toast = useToast();
  return (
    <>
      <span data-testid="in-scope">{String(useToolScope())}</span>
      <button type="button" onClick={() => toast.info('Said')}>say</button>
      <Link to="/wiki/Main">read</Link>
      <Link to="/admin/users">administer</Link>
    </>
  );
}

const show = (path) => render(
  <MemoryRouter initialEntries={[path]}>
    <Routes><Route path="/" element={<App />}><Route path="*" element={<Screen />} /></Route></Routes>
  </MemoryRouter>,
);
const capabilities = (designSystem, loading = false) => useCapabilities.mockReturnValue({ capabilities: { connectors: true, designSystem }, loading });
const scopes = () => document.querySelectorAll('[data-tool-scope]');
const settle = () => act(async () => { await import('../components/admin/AdminLayout'); });

beforeEach(() => {
  useAuth.mockReturnValue({ user: { authenticated: true, roles: ['Admin'] } });
  document.getElementById('modal-root')?.remove();
});

describe('the switch of the design system', () => {
  it.each([['off', false], ['not answered by the server', undefined], ['something else than true', 'yes']])(
    'changes nothing while it is %s', (_, value) => {
      capabilities(value);
      show('/admin/users');
      fireEvent.click(screen.getByText('say'));
      expect(screen.getByText('Said')).toBeInTheDocument();
      expect(screen.getByTestId('in-scope')).toHaveTextContent('false');
      expect(scopes()).toHaveLength(0);
      expect(document.querySelector('.admin-sidebar, .app-sidebar')).not.toHaveClass('tool-nav');
    },
  );

  it.each(['/wiki/Main', '/search', '/edit/Main', '/page-graph', '/administration-guide', '/login'])(
    'leaves %s as it is while it is on', (path) => {
      capabilities(true);
      show(path);
      fireEvent.click(screen.getByText('say'));
      expect(screen.getByTestId('in-scope')).toHaveTextContent('false');
      expect(scopes()).toHaveLength(0);
    },
  );

  it('marks the frame, the dialogs and the notices of an administration screen', async () => {
    capabilities(true);
    show('/admin/users');
    await settle();
    fireEvent.click(screen.getByText('say'));
    expect(screen.getByTestId('in-scope')).toHaveTextContent('true');
    expect(document.querySelector('.app-layout')).toHaveAttribute('data-tool-scope');
    expect(document.getElementById('modal-root')).toHaveAttribute('data-tool-scope');
    expect(screen.getByText('Said').closest('[data-tool-scope]')).not.toBeNull();
    expect(screen.getByTestId('admin-sidebar')).toHaveClass('tool-nav');
  });

  it('takes every mark away on the way back to an article, and puts it back', async () => {
    capabilities(true);
    show('/admin/users');
    await settle();
    fireEvent.click(screen.getByText('read'));
    expect(scopes()).toHaveLength(0);
    expect(screen.getByTestId('in-scope')).toHaveTextContent('false');
    fireEvent.click(screen.getByText('administer'));
    await settle();
    expect(document.getElementById('modal-root')).toHaveAttribute('data-tool-scope');
  });
});
