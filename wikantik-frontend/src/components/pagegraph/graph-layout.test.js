import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import cytoscape from 'cytoscape';
import { layoutGraph } from './graph-layout.js';

/** A wiki of `hubs` clusters with `leaves` pages each; the hubs are linked in a ring. */
function wiki(hubs, leaves) {
  const nodes = []; const edges = [];
  for (let h = 0; h < hubs; h++) {
    nodes.push({ data: { id: `h${h}` } });
    edges.push({ data: { id: `r${h}`, source: `h${h}`, target: `h${(h + 1) % hubs}` } });
    for (let l = 0; l < leaves; l++) {
      nodes.push({ data: { id: `h${h}l${l}` } });
      edges.push({ data: { id: `e${h}-${l}`, source: `h${h}`, target: `h${h}l${l}` } });
    }
  }
  return cytoscape({ headless: true, elements: { nodes, edges }, layout: { name: 'preset' } });
}
const distance = (a, b) => Math.hypot(a.position('x') - b.position('x'), a.position('y') - b.position('y'));

/** Not runAllTimers: d3-timer keeps an interval of its own until the next real frame, which a fake clock never brings. */
const finish = () => vi.advanceTimersByTime(30000);

describe('layoutGraph', () => {
  beforeEach(() => { vi.useFakeTimers(); });
  afterEach(() => { vi.useRealTimers(); });

  it('tells its end to a listener that was there before it started', () => {
    const cy = wiki(3, 4);
    const stopped = vi.fn();
    cy.on('layoutstop', stopped);
    layoutGraph(cy);
    expect(stopped).not.toHaveBeenCalled();
    finish();
    expect(stopped).toHaveBeenCalledTimes(1);
  });

  it('puts every page in a place of its own, and a page nearer to its hub than to the others', () => {
    const cy = wiki(4, 12);
    layoutGraph(cy);
    finish();
    const nodes = cy.nodes().toArray();
    expect(nodes.every((n) => Number.isFinite(n.position('x')) && Number.isFinite(n.position('y')))).toBe(true);
    for (const a of nodes) for (const b of nodes) if (a !== b) expect(distance(a, b)).toBeGreaterThan(10);
    const own = cy.nodes('[id ^= "h0l"]').map((n) => distance(n, cy.getElementById('h0')));
    const other = cy.nodes('[id ^= "h0l"]').map((n) => distance(n, cy.getElementById('h2')));
    const mean = (v) => v.reduce((s, x) => s + x, 0) / v.length;
    expect(mean(own)).toBeLessThan(mean(other));
  });

  it('gives the page back to the reader after each slice of work', () => {
    const cy = wiki(3, 4);
    let clock = 0;
    const slices = vi.spyOn(globalThis, 'setTimeout');
    layoutGraph(cy, { now: () => (clock += 10) });   // each look at the clock costs 10 ms: a slice ends after a few steps
    finish();
    expect(slices.mock.calls.length).toBeGreaterThan(20);
  });

  it('stops after its time is over and shows what it has', () => {
    const cy = wiki(3, 4);
    const stopped = vi.fn();
    cy.on('layoutstop', stopped);
    let clock = 0;
    layoutGraph(cy, { now: () => (clock += 3000) });
    finish();
    expect(stopped).toHaveBeenCalledTimes(1);
    expect(clock).toBeLessThan(30000);
  });

  it('does nothing more once it is cancelled, nor on an empty or a destroyed graph', () => {
    const cy = wiki(3, 4);
    const stopped = vi.fn();
    cy.on('layoutstop', stopped);
    layoutGraph(cy)();
    finish();
    expect(stopped).not.toHaveBeenCalled();

    const empty = cytoscape({ headless: true });
    empty.on('layoutstop', stopped);
    layoutGraph(empty);
    finish();
    expect(stopped).toHaveBeenCalledTimes(1);   // an empty graph is ready at once

    const gone = wiki(3, 4);
    layoutGraph(gone);
    gone.destroy();
    expect(() => finish()).not.toThrow();
  });
});
