import { forceCollide, forceLink, forceManyBody, forceSimulation, forceX, forceY } from 'd3-force';

// Lengths in the graph's own units. They keep the whole wiki about as wide as the labels' zoom rules expect.
const LINK_LENGTH = 120;
const PAGE_ROOM = 24;
const PUSH = -240;
const PUSH_REACH = 1200;
const STEPS = 300;

/** How long one slice may keep the page busy, and how long the whole may take before it is shown as it is. */
const SLICE_MS = 16;
const TOTAL_MS = 10000;

/**
 * Places the pages of `cy` by their links, in short slices, so that the page stays usable meanwhile: a wiki of 1,800
 * pages needs about two seconds. It fires Cytoscape's `layoutstop` at the end, always after this call has returned.
 *
 * @returns {() => void} cancels what is left of it; `layoutstop` is then not fired
 */
export function layoutGraph(cy, { now = () => performance.now() } = {}) {
  const pages = cy.nodes().map((node) => ({ id: node.id() }));
  const links = cy.edges().map((edge) => ({ source: edge.source().id(), target: edge.target().id() }));
  const simulation = forceSimulation(pages)
    .force('link', forceLink(links).id((page) => page.id).distance(LINK_LENGTH))
    .force('push', forceManyBody().strength(PUSH).distanceMax(PUSH_REACH))
    .force('room', forceCollide(PAGE_ROOM))
    .force('x', forceX().strength(0.05))
    .force('y', forceY().strength(0.05))
    .alphaDecay(1 - 0.001 ** (1 / STEPS))
    .stop();

  const started = now();
  let steps = pages.length > 0 ? STEPS : 0;
  let timer = null;

  const show = () => {
    const places = new Map(pages.map(({ id, x, y }) => [id, { x, y }]));
    cy.layout({ name: 'preset', positions: (node) => places.get(node.id()) ?? node.position(), fit: false }).run();
  };
  const slice = () => {
    if (cy.destroyed()) return;
    const from = now();
    while (steps > 0) {
      simulation.tick();
      steps--;
      const at = now();
      if (at - started > TOTAL_MS) steps = 0;
      else if (at - from >= SLICE_MS) break;
    }
    if (steps > 0) timer = setTimeout(slice, 0);
    else show();
  };
  timer = setTimeout(slice, 0);
  return () => clearTimeout(timer);
}
