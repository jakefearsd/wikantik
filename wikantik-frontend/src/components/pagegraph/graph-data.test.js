import { describe, it, expect } from 'vitest';
import { toCytoscapeElements, mergeBidirectionalEdges, mergeParallelEdges } from './graph-data.js';

const SNAPSHOT = {
  generatedAt: '2026-04-12T10:00:00Z',
  nodeCount: 4,
  edgeCount: 3,
  hubDegreeThreshold: 10,
  nodes: [
    { id: 'aaa', name: 'Hub', type: 'page', role: 'hub', provenance: 'HUMAN_AUTHORED', sourcePage: 'Hub', degreeIn: 6, degreeOut: 6, restricted: false },
    { id: 'bbb', name: 'Normal', type: 'page', role: 'normal', provenance: 'HUMAN_AUTHORED', sourcePage: 'Normal', degreeIn: 1, degreeOut: 0, restricted: false },
    { id: 'ccc', name: 'Orphan', type: 'page', role: 'orphan', provenance: 'HUMAN_AUTHORED', sourcePage: 'Orphan', degreeIn: 0, degreeOut: 0, restricted: false },
    { id: 'ddd', name: null, type: null, role: 'restricted', provenance: null, sourcePage: null, degreeIn: 1, degreeOut: 1, restricted: true },
  ],
  edges: [
    { id: 'e1', source: 'aaa', target: 'bbb', relationshipType: 'links_to', provenance: 'HUMAN_AUTHORED' },
    { id: 'e2', source: 'aaa', target: 'ddd', relationshipType: 'related_to', provenance: 'HUMAN_AUTHORED' },
    { id: 'e3', source: 'ddd', target: 'aaa', relationshipType: 'related_to', provenance: 'HUMAN_AUTHORED' },
  ],
};

describe('toCytoscapeElements', () => {
  it('maps role to CSS class', () => {
    const { nodes } = toCytoscapeElements(SNAPSHOT);
    const hub = nodes.find(n => n.data.id === 'aaa');
    expect(hub.classes).toContain('role-hub');
    const orphan = nodes.find(n => n.data.id === 'ccc');
    expect(orphan.classes).toContain('role-orphan');
    const restricted = nodes.find(n => n.data.id === 'ddd');
    expect(restricted.classes).toContain('role-restricted');
  });

  it('assigns the single page-link color to all edges', () => {
    const { edges } = toCytoscapeElements(SNAPSHOT);
    for (const e of edges) {
      expect(e.data.edgeColor).toBe('#94a3b8');
    }
  });

  it('preserves restricted nodes with null fields', () => {
    const { nodes } = toCytoscapeElements(SNAPSHOT);
    const restricted = nodes.find(n => n.data.id === 'ddd');
    expect(restricted.data.name).toBeNull();
    expect(restricted.data.restricted).toBe(true);
  });

  it('passes through node metadata', () => {
    const { nodes } = toCytoscapeElements(SNAPSHOT);
    const hub = nodes.find(n => n.data.id === 'aaa');
    expect(hub.data.role).toBe('hub');
    expect(hub.data.degreeIn).toBe(6);
    expect(hub.data.degreeOut).toBe(6);
    expect(hub.data.sourcePage).toBe('Hub');
  });
});

describe('mergeBidirectionalEdges', () => {
  it('collapses matching pairs into bidirectional edge', () => {
    const edges = [
      { id: 'e2', source: 'aaa', target: 'ddd', relationshipType: 'related_to' },
      { id: 'e3', source: 'ddd', target: 'aaa', relationshipType: 'related_to' },
    ];
    const merged = mergeBidirectionalEdges(edges);
    expect(merged).toHaveLength(1);
    expect(merged[0].bidirectional).toBe(true);
  });

  it('does not collapse different relationship types', () => {
    const edges = [
      { id: 'e1', source: 'aaa', target: 'bbb', relationshipType: 'links_to' },
      { id: 'e2', source: 'bbb', target: 'aaa', relationshipType: 'related_to' },
    ];
    const merged = mergeBidirectionalEdges(edges);
    expect(merged).toHaveLength(2);
    expect(merged.every(e => !e.bidirectional)).toBe(true);
  });

  it('preserves singletons', () => {
    const edges = [
      { id: 'e1', source: 'aaa', target: 'bbb', relationshipType: 'links_to' },
    ];
    const merged = mergeBidirectionalEdges(edges);
    expect(merged).toHaveLength(1);
    expect(merged[0].bidirectional).toBeFalsy();
  });

  it('does not mark two same-direction duplicate edges as bidirectional', () => {
    const edges = [
      { id: 'e1', source: 'aaa', target: 'bbb', relationshipType: 'links_to' },
      { id: 'e2', source: 'aaa', target: 'bbb', relationshipType: 'links_to' },
    ];
    const merged = mergeBidirectionalEdges(edges);
    expect(merged.every(e => !e.bidirectional)).toBe(true);
  });

  it('is stable across ordering', () => {
    const edges1 = [
      { id: 'e2', source: 'aaa', target: 'ddd', relationshipType: 'related_to' },
      { id: 'e3', source: 'ddd', target: 'aaa', relationshipType: 'related_to' },
    ];
    const edges2 = [
      { id: 'e3', source: 'ddd', target: 'aaa', relationshipType: 'related_to' },
      { id: 'e2', source: 'aaa', target: 'ddd', relationshipType: 'related_to' },
    ];
    const m1 = mergeBidirectionalEdges(edges1);
    const m2 = mergeBidirectionalEdges(edges2);
    expect(m1[0].source).toBe(m2[0].source);
    expect(m1[0].target).toBe(m2[0].target);
  });
});

describe('mergeParallelEdges', () => {
  it('collapses edges between same pair into one composite edge', () => {
    const edges = [
      { id: 'e1', source: 'aaa', target: 'bbb', relationshipType: 'links_to', provenance: 'HUMAN_AUTHORED' },
      { id: 'e2', source: 'aaa', target: 'bbb', relationshipType: 'related_to', provenance: 'HUMAN_AUTHORED' },
    ];
    const merged = mergeParallelEdges(edges);
    expect(merged).toHaveLength(1);
    expect(merged[0].relationshipTypes).toEqual(['links_to', 'related_to']);
    expect(merged[0].source).toBe('aaa');
    expect(merged[0].target).toBe('bbb');
  });

  it('keeps edges between different pairs separate', () => {
    const edges = [
      { id: 'e1', source: 'aaa', target: 'bbb', relationshipType: 'links_to', provenance: 'HUMAN_AUTHORED' },
      { id: 'e2', source: 'aaa', target: 'ccc', relationshipType: 'links_to', provenance: 'HUMAN_AUTHORED' },
    ];
    const merged = mergeParallelEdges(edges);
    expect(merged).toHaveLength(2);
  });

  it('preserves singleton edges with a single-element types array', () => {
    const edges = [
      { id: 'e1', source: 'aaa', target: 'bbb', relationshipType: 'links_to', provenance: 'HUMAN_AUTHORED' },
    ];
    const merged = mergeParallelEdges(edges);
    expect(merged).toHaveLength(1);
    expect(merged[0].relationshipTypes).toEqual(['links_to']);
  });

  it('preserves bidirectional flag', () => {
    const edges = [
      { id: 'e1', source: 'aaa', target: 'bbb', relationshipType: 'links_to', bidirectional: true },
      { id: 'e2', source: 'aaa', target: 'bbb', relationshipType: 'related_to' },
    ];
    const merged = mergeParallelEdges(edges);
    expect(merged[0].bidirectional).toBe(true);
  });

  it('deduplicates relationship types', () => {
    const edges = [
      { id: 'e1', source: 'aaa', target: 'bbb', relationshipType: 'links_to' },
      { id: 'e2', source: 'aaa', target: 'bbb', relationshipType: 'links_to' },
    ];
    const merged = mergeParallelEdges(edges);
    expect(merged[0].relationshipTypes).toEqual(['links_to']);
  });
});

describe('toCytoscapeElements parallel merge', () => {
  it('produces composite label for multi-type edges', () => {
    const snap = {
      ...SNAPSHOT,
      edges: [
        { id: 'e1', source: 'aaa', target: 'bbb', relationshipType: 'links_to', provenance: 'HUMAN_AUTHORED' },
        { id: 'e2', source: 'aaa', target: 'bbb', relationshipType: 'related_to', provenance: 'HUMAN_AUTHORED' },
      ],
    };
    const { edges } = toCytoscapeElements(snap);
    expect(edges).toHaveLength(1);
    expect(edges[0].data.relationshipTypes).toEqual(['links_to', 'related_to']);
    expect(edges[0].data.edgeLabel).toBe('links_to · related_to');
    expect(edges[0].data.compositeWidth).toBeGreaterThan(1);
  });

  it('sets compositeWidth to 1 for single-type edges', () => {
    const { edges } = toCytoscapeElements(SNAPSHOT);
    const linksTo = edges.find(e => e.data.relationshipTypes.includes('links_to'));
    expect(linksTo.data.compositeWidth).toBe(1);
  });
});

describe('edge palette', () => {
  it('always returns the single page-link color regardless of relationship type', () => {
    const snap = { ...SNAPSHOT, edges: [
      { id: 'x', source: 'aaa', target: 'bbb', relationshipType: 'custom_type', provenance: 'HUMAN_AUTHORED' },
    ]};
    const color = toCytoscapeElements(snap).edges[0].data.edgeColor;
    expect(color).toBe('#94a3b8');
  });
});

describe('toCytoscapeElements with filter output', () => {
  const snapshot = {
    nodes: [
      { id: 'a', name: 'A', type: 'article', role: 'normal', restricted: false, cluster: 'math', tags: [], status: 'active' },
      { id: 'b', name: 'B', type: 'hub', role: 'hub', restricted: false, cluster: 'math', tags: [], status: 'active' },
    ],
    edges: [
      { id: 'e1', source: 'a', target: 'b', relationshipType: 'links_to', provenance: 'HUMAN_AUTHORED' },
    ],
  };

  it('applies hidden class to nodes not in visibleNodeIds', () => {
    const filter = {
      visibleNodeIds: new Set(['b']),
      fadedNodeIds: new Set(),
      visibleEdgeIds: new Set(),
      fadedEdgeIds: new Set(),
      nodeColor: new Map(),
    };
    const { nodes } = toCytoscapeElements(snapshot, filter);
    const nodeA = nodes.find(n => n.data.id === 'a');
    expect(nodeA.classes).toContain('hidden');
  });

  it('applies faded class to nodes in fadedNodeIds', () => {
    const filter = {
      visibleNodeIds: new Set(['a', 'b']),
      fadedNodeIds: new Set(['a']),
      visibleEdgeIds: new Set(['e1']),
      fadedEdgeIds: new Set(),
      nodeColor: new Map(),
    };
    const { nodes } = toCytoscapeElements(snapshot, filter);
    const nodeA = nodes.find(n => n.data.id === 'a');
    expect(nodeA.classes).toContain('faded');
  });

  it('attaches clusterColor data from nodeColor map', () => {
    const filter = {
      visibleNodeIds: new Set(['a', 'b']),
      fadedNodeIds: new Set(),
      visibleEdgeIds: new Set(['e1']),
      fadedEdgeIds: new Set(),
      nodeColor: new Map([['a', '#123456']]),
    };
    const { nodes } = toCytoscapeElements(snapshot, filter);
    const nodeA = nodes.find(n => n.data.id === 'a');
    expect(nodeA.data.clusterColor).toBe('#123456');
  });

  it('with no filter argument, behaves as before (all visible, no new classes)', () => {
    const { nodes } = toCytoscapeElements(snapshot);
    const nodeA = nodes.find(n => n.data.id === 'a');
    expect(nodeA.classes).not.toContain('hidden');
    expect(nodeA.classes).not.toContain('faded');
  });
});

describe('toCytoscapeElements edge id uniqueness', () => {
  it('never lets a merged bidirectional id equal a real edge id', () => {
    const node = id => ({ id, name: id, type: 'page', role: 'normal', restricted: false, degreeIn: 0, degreeOut: 0 });
    const snap = {
      nodes: [node('A'), node('B'), node('C')],
      edges: [
        { id: 'pl-x', source: 'A', target: 'B', relationshipType: 'page-link', provenance: 'HUMAN_AUTHORED' },
        { id: 'pl-y', source: 'B', target: 'A', relationshipType: 'page-link', provenance: 'HUMAN_AUTHORED' },
        { id: 'pl-x-bidi', source: 'A', target: 'C', relationshipType: 'page-link', provenance: 'HUMAN_AUTHORED' },
      ],
    };
    const { edges } = toCytoscapeElements(snap);
    expect(edges).toHaveLength(2);
    const ids = edges.map(e => e.data.id);
    expect(new Set(ids).size).toBe(2);
  });
});
