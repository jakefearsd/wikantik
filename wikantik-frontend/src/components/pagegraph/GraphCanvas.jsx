import { useRef, useEffect, useCallback } from 'react';
import CytoscapeComponent from 'react-cytoscapejs';
import { graphStylesheet } from './graph-style.js';
import { graphSummary } from './graph-a11y.js';
import { layoutGraph } from './graph-layout.js';

const LAYOUT_TIMEOUT_MS = 15000;

/**
 * The Cytoscape canvas. `elements` come from graph-data's toCytoscapeElements; `selectedId` dims everything outside
 * that node's neighbourhood; `hiddenEdgeTypes` (Set) and `onlyAnomalies` toggle the 'hidden' class; `focusNodeId`
 * is centred and selected once the first layout stops. `onReady` fires when the layout stops or times out after
 * LAYOUT_TIMEOUT_MS. `stylesheet` defaults to the Page Graph stylesheet.
 *
 * The Cytoscape instance is also published as `window.cy`, which GraphZoomSlider and PageGraphView read: only one
 * canvas may be mounted at a time.
 */
export default function GraphCanvas({
  elements, selectedId, hiddenEdgeTypes, onlyAnomalies,
  focusNodeId, onNodeClick, onBackgroundClick, onReady, onLayoutTimeout,
  stylesheet = graphStylesheet,
}) {
  const cyRef = useRef(null);
  const layoutTimeoutRef = useRef(null);
  const cancelLayoutRef = useRef(() => {});
  const tooltipRef = useRef(null);

  // The newest props, read by the handlers below: they are attached once per cy instance, not once per render.
  const latest = useRef({ onNodeClick, onBackgroundClick, onReady, onLayoutTimeout, focusNodeId });
  useEffect(() => {
    latest.current = { onNodeClick, onBackgroundClick, onReady, onLayoutTimeout, focusNodeId };
  });
  const attachedCyRef = useRef(null);
  const layoutDoneRef = useRef(false);

  const clearWatchdog = useCallback(() => {
    if (layoutTimeoutRef.current) {
      clearTimeout(layoutTimeoutRef.current);
      layoutTimeoutRef.current = null;
    }
  }, []);

  const armWatchdog = useCallback((cy) => {
    clearWatchdog();
    layoutTimeoutRef.current = setTimeout(() => {
      layoutTimeoutRef.current = null;
      layoutDoneRef.current = true;
      cancelLayoutRef.current();
      cy.stop();
      if (latest.current.onLayoutTimeout) latest.current.onLayoutTimeout();
      latest.current.onReady();
    }, LAYOUT_TIMEOUT_MS);
  }, [clearWatchdog]);

  const attachHandlers = useCallback((cy) => {
    cy.on('tap', 'node', (evt) => {
      latest.current.onNodeClick(evt.target.id());
    });
    cy.on('tap', (evt) => {
      if (evt.target === cy) {
        latest.current.onBackgroundClick();
      }
    });

    cy.on('mouseover', 'node', (evt) => {
      const node = evt.target;
      const name = node.data('label');
      if (!name || !tooltipRef.current) return;
      const pos = node.renderedPosition();
      const container = cy.container().getBoundingClientRect();
      tooltipRef.current.textContent = name;
      tooltipRef.current.style.display = 'block';
      tooltipRef.current.style.left = `${pos.x + container.left + 12}px`;
      tooltipRef.current.style.top = `${pos.y + container.top - 8}px`;
    });
    cy.on('mouseout', 'node', () => {
      if (tooltipRef.current) tooltipRef.current.style.display = 'none';
    });

    cy.on('layoutstop', () => {
      layoutDoneRef.current = true;
      clearWatchdog();
      const { focusNodeId: focusId, onNodeClick: click, onReady: ready } = latest.current;
      if (focusId) {
        const target = cy.getElementById(focusId);
        if (target.length > 0) {
          cy.animate({ center: { eles: target }, zoom: 1.2 }, { duration: 300 });
          click(focusId);
        }
      } else {
        cy.fit(undefined, 30);
      }
      ready();
    });

    layoutDoneRef.current = false;
    armWatchdog(cy);

    window.cy = cy;
    // Last: the end of the layout is told only to those who listen by then.
    cancelLayoutRef.current = layoutGraph(cy);
  }, [armWatchdog, clearWatchdog]);

  // react-cytoscapejs calls the `cy` prop on every update: attach to each instance only once.
  const onCy = useCallback((cy) => {
    cyRef.current = cy;
    if (attachedCyRef.current !== cy) {
      attachedCyRef.current = cy;
      attachHandlers(cy);
    }
  }, [attachHandlers]);

  // StrictMode runs this effect's cleanup and then the effect again on the same instance: an attached instance
  // whose layout the cleanup cancelled gets its layout and its watchdog again.
  useEffect(() => {
    const cy = cyRef.current;
    if (cy && attachedCyRef.current === cy && !layoutDoneRef.current && !layoutTimeoutRef.current) {
      armWatchdog(cy);
      cancelLayoutRef.current = layoutGraph(cy);
    }
    return () => {
      clearWatchdog();
      cancelLayoutRef.current();
    };
  }, [armWatchdog, clearWatchdog]);

  useEffect(() => {
    if (!cyRef.current) return;
    const cy = cyRef.current;
    cy.elements().removeClass('dimmed');
    if (!selectedId) return;
    const selected = cy.getElementById(selectedId);
    if (selected.length === 0) return;
    selected.select();
    const neighborhood = selected.closedNeighborhood();
    cy.elements().not(neighborhood).addClass('dimmed');
  }, [selectedId]);

  useEffect(() => {
    if (!cyRef.current) return;
    const cy = cyRef.current;
    cy.edges().forEach(edge => {
      const types = edge.data('relationshipTypes') || [edge.data('relationshipType')];
      const allHidden = hiddenEdgeTypes && types.every(t => hiddenEdgeTypes.has(t));
      if (allHidden) {
        edge.addClass('hidden');
      } else {
        edge.removeClass('hidden');
      }
    });
  }, [hiddenEdgeTypes]);

  useEffect(() => {
    if (!cyRef.current) return;
    const cy = cyRef.current;
    if (onlyAnomalies) {
      cy.nodes().forEach(node => {
        const role = node.data('role');
        if (role !== 'orphan' && role !== 'stub') {
          node.addClass('hidden');
        }
      });
      cy.edges().addClass('hidden');
    } else {
      cy.nodes().removeClass('hidden');
      cy.edges().removeClass('hidden');
    }
  }, [onlyAnomalies]);

  useEffect(() => {
    if (!cyRef.current) return;
    const cy = cyRef.current;
    let baseZoom = null;

    const applySemanticZoom = () => {
      const zoom = cy.zoom();
      if (baseZoom === null) baseZoom = zoom;
      const ratio = baseZoom / zoom;
      const scale = Math.max(0.3, Math.min(ratio, 3));

      cy.nodes().forEach(node => {
        const bw = node.data('_baseW');
        const bh = node.data('_baseH');
        if (bw != null) {
          node.style('width', bw * scale);
          node.style('height', bh * scale);
        }
        node.style('font-size', 10 * scale);

        const isSelected = node.selected();
        const isNeighbor = selectedId && cy.getElementById(selectedId).closedNeighborhood().has(node);
        if (zoom / baseZoom > 1.5 || (zoom < baseZoom * 0.6 && !isSelected && !isNeighbor)) {
          node.style('label', '');
        } else {
          node.style('label', node.data('label'));
        }
      });

      cy.edges().forEach(edge => {
        const bw = edge.data('compositeWidth') || 1;
        edge.style('width', bw * scale);
        edge.style('font-size', 7 * scale);
        edge.style('arrow-scale', 0.6 * scale);
      });
    };

    const captureBaseSizes = () => {
      cy.nodes().forEach(node => {
        if (node.data('_baseW') == null) {
          node.data('_baseW', node.numericStyle('width'));
          node.data('_baseH', node.numericStyle('height'));
        }
      });
      baseZoom = cy.zoom();
      applySemanticZoom();
    };

    cy.on('zoom', applySemanticZoom);
    cy.on('layoutstop', captureBaseSizes);
    if (cy.nodes().length > 0) captureBaseSizes();

    return () => {
      cy.off('zoom', applySemanticZoom);
      cy.off('layoutstop', captureBaseSizes);
    };
  }, [selectedId]);

  const summary = graphSummary(elements);

  return (
    <div className="graph-canvas-container" role="img" aria-label={summary}>
      <p className="sr-only">{summary}</p>
      <CytoscapeComponent
        elements={CytoscapeComponent.normalizeElements(elements)}
        stylesheet={stylesheet}
        style={{ width: '100%', height: '100%' }}
        cy={onCy}
      />
      <div ref={tooltipRef} style={{
        display: 'none', position: 'fixed', pointerEvents: 'none',
        background: 'var(--bg, #fff)', border: '1px solid var(--border, #e2e8f0)',
        borderRadius: 4, padding: '2px 6px', fontSize: '0.8rem', zIndex: 30,
        boxShadow: '0 2px 4px rgba(0,0,0,0.1)',
      }} />
    </div>
  );
}
