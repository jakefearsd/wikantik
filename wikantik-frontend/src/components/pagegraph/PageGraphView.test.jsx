import { describe, it, expect, vi, beforeEach, describe as d2, it as i2, vi as v2, beforeEach as b2 } from 'vitest';
import { fireEvent as f2 } from '@testing-library/react';
import { screen, waitFor, act } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { renderWithQueryClient } from '../../test/queryClient';

const MOCK_SNAPSHOT = {
  generatedAt: '2026-04-12T14:32:00Z',
  nodeCount: 2,
  edgeCount: 1,
  hubDegreeThreshold: 10,
  nodes: [
    { id: 'aaa', name: 'PageA', type: 'page', role: 'normal', provenance: 'HUMAN_AUTHORED', sourcePage: 'PageA', degreeIn: 1, degreeOut: 0, restricted: false },
    { id: 'bbb', name: 'PageB', type: 'page', role: 'normal', provenance: 'HUMAN_AUTHORED', sourcePage: 'PageB', degreeIn: 0, degreeOut: 1, restricted: false },
  ],
  edges: [
    { id: 'e1', source: 'bbb', target: 'aaa', relationshipType: 'links_to', provenance: 'HUMAN_AUTHORED' },
  ],
};

vi.mock('../../api/client', () => ({
  api: {
    pageGraph: {
      getSnapshot: vi.fn(),
    },
  },
}));

const canvasProps = vi.hoisted(() => ({ current: null }));
vi.mock('./GraphCanvas.jsx', () => ({
  default: (props) => {
    canvasProps.current = props;
    return <div data-testid="graph-canvas">Canvas: {props.elements.nodes.length} nodes</div>;
  },
}));

import { api } from '../../api/client';
import PageGraphView from './PageGraphView.jsx';

describe('PageGraphView', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('shows loading then canvas on success', async () => {
    api.pageGraph.getSnapshot.mockResolvedValue(MOCK_SNAPSHOT);
    renderWithQueryClient(<MemoryRouter initialEntries={['/page-graph']}><PageGraphView /></MemoryRouter>);
    expect(screen.getByText(/loading/i)).toBeTruthy();
    expect(await screen.findByTestId('graph-canvas')).toBeTruthy();
  });

  it('shows 401 error for unauthorized', async () => {
    api.pageGraph.getSnapshot.mockRejectedValue(Object.assign(new Error('Unauthorized'), { status: 401 }));
    renderWithQueryClient(<MemoryRouter initialEntries={['/page-graph']}><PageGraphView /></MemoryRouter>);
    expect(await screen.findByText('Sign in to view the Page Graph.')).toBeTruthy();
  });

  it('shows server error for 5xx', async () => {
    api.pageGraph.getSnapshot.mockRejectedValue(Object.assign(new Error('Server error'), { status: 500 }));
    renderWithQueryClient(<MemoryRouter initialEntries={['/page-graph']}><PageGraphView /></MemoryRouter>);
    expect(await screen.findByText(/unavailable/i)).toBeTruthy();
  });

  it('shows empty state for zero nodes', async () => {
    api.pageGraph.getSnapshot.mockResolvedValue({ ...MOCK_SNAPSHOT, nodeCount: 0, nodes: [], edges: [] });
    renderWithQueryClient(<MemoryRouter initialEntries={['/page-graph']}><PageGraphView /></MemoryRouter>);
    expect(await screen.findByText(/empty/i)).toBeTruthy();
  });

  it('shows empty-for-you when all nodes restricted', async () => {
    api.pageGraph.getSnapshot.mockResolvedValue({
      ...MOCK_SNAPSHOT,
      nodes: [{ id: 'x', name: null, role: 'restricted', restricted: true, degreeIn: 0, degreeOut: 0 }],
    });
    renderWithQueryClient(<MemoryRouter initialEntries={['/page-graph']}><PageGraphView /></MemoryRouter>);
    expect(await screen.findByText(/don't have permission/i)).toBeTruthy();
  });
});

d2('PageGraphView with FilterPanel', () => {
  const snap = {
    generatedAt: new Date().toISOString(), nodeCount: 2, edgeCount: 1,
    hubDegreeThreshold: 10,
    nodes: [
      { id: 'a', name: 'A', type: 'hub', role: 'hub', restricted: false, cluster: 'math', tags: [], status: 'active', degreeIn: 0, degreeOut: 1, provenance: 'HUMAN_AUTHORED', sourcePage: 'A' },
      { id: 'b', name: 'B', type: 'article', role: 'normal', restricted: false, cluster: 'math', tags: [], status: 'active', degreeIn: 1, degreeOut: 0, provenance: 'HUMAN_AUTHORED', sourcePage: 'B' },
    ],
    edges: [{ id: 'e1', source: 'a', target: 'b', relationshipType: 'links_to', provenance: 'HUMAN_AUTHORED' }],
  };

  b2(() => { v2.clearAllMocks(); });

  i2('renders FilterPanel and writes preset param to URL on preset click', async () => {
    api.pageGraph.getSnapshot.mockResolvedValue(snap);
    const replace = v2.spyOn(window.history, 'replaceState');
    renderWithQueryClient(<MemoryRouter initialEntries={['/page-graph']}><PageGraphView /></MemoryRouter>);
    expect(await screen.findByRole('button', { name: /backbone/i })).toBeInTheDocument();
    f2.click(screen.getByRole('button', { name: /backbone/i }));
    await waitFor(() => {
      const calls = replace.mock.calls.map(c => c[2] || '');
      expect(calls.some(url => url.includes('preset=backbone'))).toBe(true);
    });
  });
});

describe('PageGraphView refresh', () => {
  beforeEach(() => { vi.clearAllMocks(); });

  it('graph refresh keeps the selected node', async () => {
    const mk = () => ({
      generatedAt: new Date().toISOString(), nodeCount: 2, edgeCount: 1, hubDegreeThreshold: 10,
      nodes: [
        { id: 'a1', name: 'A', type: 'article', role: 'normal', restricted: false, cluster: 'm', tags: [], status: 'active', degreeIn: 0, degreeOut: 1, provenance: 'HUMAN_AUTHORED', sourcePage: 'A' },
        { id: 'b1', name: 'B', type: 'article', role: 'normal', restricted: false, cluster: 'm', tags: [], status: 'active', degreeIn: 1, degreeOut: 0, provenance: 'HUMAN_AUTHORED', sourcePage: 'B' },
      ],
      edges: [{ id: 'e1', source: 'a1', target: 'b1', relationshipType: 'links_to', provenance: 'HUMAN_AUTHORED' }],
    });
    const second = mk();
    second.nodes = second.nodes.map((n) => ({ ...n, id: n.id + 'x' }));
    second.edges = [{ ...second.edges[0], source: 'a1x', target: 'b1x' }];
    api.pageGraph.getSnapshot.mockResolvedValueOnce(mk()).mockResolvedValue(second);
    canvasProps.current = null;
    renderWithQueryClient(<MemoryRouter initialEntries={['/page-graph']}><PageGraphView /></MemoryRouter>);
    await screen.findByTestId('graph-canvas');
    act(() => canvasProps.current.onNodeClick('b1'));
    expect(canvasProps.current.selectedId).toBe('b1');
    f2.click(screen.getByRole('button', { name: /refresh/i }));
    await waitFor(() => expect(api.pageGraph.getSnapshot).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(canvasProps.current?.selectedId).toBe('b1x'));
  });
});
