import { StrictMode } from 'react';
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render } from '@testing-library/react';

// A fake Cytoscape instance that counts handler registrations; the mocked component hands it to the `cy`
// prop on every render, as react-cytoscapejs does.
const fakeCy = vi.hoisted(() => ({ on: null, stop: null, handlers: [] }));
vi.mock('react-cytoscapejs', () => ({
  default: Object.assign(
    ({ cy }) => { cy(fakeCy.instance); return <canvas data-testid="cytoscape-mock" />; },
    { normalizeElements: (els) => els },
  ),
}));
const layout = vi.hoisted(() => ({ start: null, cancel: null }));
vi.mock('./graph-layout.js', () => ({ layoutGraph: (cy) => layout.start(cy) }));

import GraphCanvas from './GraphCanvas.jsx';

const ELEMENTS = { nodes: [{ data: { id: 'a', cluster: 'x', label: 'A', role: 'normal' } }], edges: [] };

function props(extra = {}) {
  return {
    elements: ELEMENTS, selectedId: null, hiddenEdgeTypes: new Set(), onlyAnomalies: false, focusNodeId: null,
    onNodeClick: vi.fn(), onBackgroundClick: vi.fn(), onReady: vi.fn(), onLayoutTimeout: vi.fn(), ...extra,
  };
}

function newCy() {
  const cy = {
    on: vi.fn((event) => { fakeCy.handlers.push(event); }),
    off: vi.fn(), stop: vi.fn(), fit: vi.fn(), animate: vi.fn(),
    elements: () => ({ removeClass: () => {} }), edges: () => ({ forEach: () => {}, addClass: () => {}, removeClass: () => {} }),
    nodes: () => ({ forEach: () => {}, length: 0, addClass: () => {}, removeClass: () => {} }),
    getElementById: () => ({ length: 0 }), zoom: () => 1,
  };
  return cy;
}

describe('GraphCanvas handlers and layout watchdog', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    fakeCy.handlers = [];
    fakeCy.instance = newCy();
    layout.cancel = vi.fn();
    layout.start = vi.fn(() => layout.cancel);
  });
  afterEach(() => { vi.useRealTimers(); });

  it('attaches handlers once per cy instance and arms one watchdog, however often it re-renders', () => {
    const p = props();
    const { rerender } = render(<GraphCanvas {...p} />);
    rerender(<GraphCanvas {...p} selectedId="a" />);
    rerender(<GraphCanvas {...p} selectedId="a" onlyAnomalies />);
    const taps = fakeCy.instance.on.mock.calls.filter(([e]) => e === 'tap').length;
    expect(taps).toBe(2);
    expect(fakeCy.handlers.filter((e) => e === 'mouseover').length).toBe(1);
    vi.advanceTimersByTime(15000);
    expect(p.onReady).toHaveBeenCalledTimes(1);
    expect(p.onLayoutTimeout).toHaveBeenCalledTimes(1);
  });

  it('keeps the watchdog under StrictMode double effects, and clears it on a real unmount', () => {
    const p = props();
    const { unmount } = render(<StrictMode><GraphCanvas {...p} /></StrictMode>);
    vi.advanceTimersByTime(15000);
    expect(p.onLayoutTimeout).toHaveBeenCalledTimes(1);

    const q = props();
    const second = render(<GraphCanvas {...q} />);
    second.unmount();
    vi.advanceTimersByTime(15000);
    expect(q.onLayoutTimeout).not.toHaveBeenCalled();
    unmount();
  });

  it('calls the latest callbacks from handlers attached earlier', () => {
    const p = props();
    const { rerender } = render(<GraphCanvas {...p} />);
    const next = props();
    rerender(<GraphCanvas {...next} />);
    vi.advanceTimersByTime(15000);
    expect(next.onReady).toHaveBeenCalledTimes(1);
    expect(p.onReady).not.toHaveBeenCalled();
  });

  it('lays the graph out once, and only after it listens for the end', () => {
    layout.start = vi.fn((cy) => {   // a layout that ends at once, as one of an empty graph does
      cy.on.mock.calls.filter(([e]) => e === 'layoutstop').forEach(([, heard]) => heard());
      return layout.cancel;
    });
    const p = props();
    const { rerender } = render(<GraphCanvas {...p} />);
    rerender(<GraphCanvas {...p} selectedId="a" />);
    expect(layout.start).toHaveBeenCalledTimes(1);
    expect(p.onReady).toHaveBeenCalledTimes(1);
    vi.advanceTimersByTime(15000);
    expect(p.onLayoutTimeout).not.toHaveBeenCalled();
  });

  it('cancels a layout that is still running when the page is left', () => {
    const { unmount } = render(<GraphCanvas {...props()} />);
    expect(layout.cancel).not.toHaveBeenCalled();
    unmount();
    expect(layout.cancel).toHaveBeenCalled();
  });
});
