import { useState, useEffect, useMemo, useCallback } from 'react';
import { useSearchParams, useNavigate } from 'react-router-dom';
import { usePageGraphSnapshot } from '../../queries/pages';
import { formatTime } from '../../utils/datetime';
import { toCytoscapeElements } from './graph-data.js';
import { applyFilters } from './filter-engine.js';
import { paramsToFilterState, filterStateToParams } from './filter-url.js';
import FilterPanel from './FilterPanel.jsx';
import GraphCanvas from './GraphCanvas.jsx';
import GraphToolbar from './GraphToolbar.jsx';
import GraphLegend from './GraphLegend.jsx';
import GraphZoomSlider from './GraphZoomSlider.jsx';
import GraphDetailsDrawer from './GraphDetailsDrawer.jsx';
import GraphErrorState from './GraphErrorState.jsx';
import GraphErrorBoundary from './GraphErrorBoundary.jsx';
import GraphLoadingFallback from './GraphLoadingFallback.jsx';
import { setEdgeTypeHidden, setShowOrphansStubs } from './filter-state.js';
import { colorForCluster } from './filter-engine.js';
import './graph.css';

// Loading / error / ready and the error variant, derived from the query.
function interpretQuery(query) {
  if (query.isPending || query.isFetching) return { fetchState: 'loading', errorVariant: null };
  if (query.isError) {
    const status = query.error?.status;
    return { fetchState: 'error', errorVariant: status === 401 ? 'unauthorized' : status === 403 ? 'forbidden' : 'server' };
  }
  const data = query.data;
  if (data.nodeCount === 0) return { fetchState: 'error', errorVariant: 'empty' };
  if (data.nodes.every(n => n.restricted)) return { fetchState: 'error', errorVariant: 'empty-for-you' };
  return { fetchState: 'ready', errorVariant: null };
}

export default function PageGraphView() {
  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  // Captured once on mount: the deep-link focus target shouldn't change as
  // the URL is later rewritten (filters, tier) by this component itself.
  const [focusParam] = useState(() => searchParams.get('focus'));

  const query = usePageGraphSnapshot();
  const snapshot = query.data ?? null;
  const [selectedId, setSelectedId] = useState(null);
  const [filterState, setFilterState] = useState(() => paramsToFilterState(searchParams));
  const [layoutDone, setLayoutDone] = useState(false);

  useEffect(() => {
    const next = filterStateToParams(filterState, new URLSearchParams(window.location.search));
    const qs = next.toString();
    const url = qs ? `${window.location.pathname}?${qs}` : window.location.pathname;
    window.history.replaceState(null, '', url);
  }, [filterState]);

  // Loading / error / ready, derived from the query. Refresh and Retry are both refetch(), which goes back to
  // loading (the previous snapshot is kept in the query, but the view shows the loading fallback as it always did).
  const { fetchState, errorVariant } = interpretQuery(query);

  const focusNodeId = useMemo(() => {
    if (!focusParam || !snapshot) return null;
    const match = snapshot.nodes.find(n => n.name === focusParam && !n.restricted);
    return match?.id || null;
  }, [snapshot, focusParam]);

  const filterResult = useMemo(() => {
    if (!snapshot || fetchState !== 'ready') return null;
    return applyFilters(snapshot, filterState, focusNodeId);
  }, [snapshot, fetchState, filterState, focusNodeId]);

  const elements = useMemo(() => {
    if (!snapshot || fetchState !== 'ready') return { nodes: [], edges: [] };
    return toCytoscapeElements(snapshot, filterResult);
  }, [snapshot, fetchState, filterResult]);

  const edgeTypes = useMemo(() => {
    if (!snapshot) return [];
    return [...new Set(snapshot.edges.map(e => e.relationshipType))].sort();
  }, [snapshot]);

  /* edgeTypes kept for GraphToolbar edge-filter popover; not passed to GraphLegend */

  const clusterList = useMemo(() => {
    if (!snapshot) return [];
    const seen = new Map();
    for (const n of snapshot.nodes) {
      if (n.cluster && !seen.has(n.cluster)) seen.set(n.cluster, colorForCluster(n.cluster));
    }
    return [...seen.entries()].map(([name, color]) => ({ name, color }));
  }, [snapshot]);

  const timestamp = useMemo(() => {
    if (!snapshot?.generatedAt) return '';
    return formatTime(snapshot.generatedAt);
  }, [snapshot]);

  const selectedNode = useMemo(() => {
    if (!selectedId || !snapshot) return null;
    return snapshot.nodes.find(n => n.id === selectedId) || null;
  }, [selectedId, snapshot]);

  const incidentEdges = useMemo(() => {
    if (!selectedId || !snapshot) return [];
    const nodeMap = new Map(snapshot.nodes.map(n => [n.id, n]));
    return snapshot.edges
      .filter(e => e.source === selectedId || e.target === selectedId)
      .map(e => {
        const isIncoming = e.target === selectedId;
        const neighborId = isIncoming ? e.source : e.target;
        const neighbor = nodeMap.get(neighborId);
        return {
          ...e,
          direction: isIncoming ? 'in' : 'out',
          neighborId,
          neighborName: neighbor?.name || null,
          neighborRestricted: neighbor?.restricted || false,
        };
      });
  }, [selectedId, snapshot]);

  const handleNodeClick = useCallback((nodeId) => setSelectedId(nodeId), []);
  const handleBackgroundClick = useCallback(() => setSelectedId(null), []);
  const handleReady = useCallback(() => setLayoutDone(true), []);
  const handleOpenPage = useCallback((pageName) => navigate(`/wiki/${encodeURIComponent(pageName)}`), [navigate]);

  const handleToggleEdgeType = useCallback((type) => {
    setFilterState(prev => setEdgeTypeHidden(prev, type, !prev.hiddenEdgeTypes.has(type)));
  }, []);

  const handleToggleOrphans = useCallback(() => {
    setFilterState(prev => setShowOrphansStubs(prev, !prev.showOrphansStubs));
  }, []);

  // Refresh keeps the selected node by name: the refetched snapshot has new ids, so the selection is re-pointed.
  const handleRefresh = useCallback(async () => {
    const prevSelectedName = selectedNode?.name;
    const { data } = await query.refetch();
    if (prevSelectedName && data) {
      const match = data.nodes.find(n => n.name === prevSelectedName);
      setSelectedId(match ? match.id : null);
    }
  }, [selectedNode, query]);

  useEffect(() => {
    const handler = (e) => { if (e.key === 'Escape') setSelectedId(null); };
    window.addEventListener('keydown', handler);
    return () => window.removeEventListener('keydown', handler);
  }, []);

  if (fetchState === 'loading') return <GraphLoadingFallback />;
  if (fetchState === 'error') return <GraphErrorState variant={errorVariant} onRetry={() => { query.refetch(); }} />;

  const noVisibleNodes = filterResult && filterResult.visibleNodeIds.size === 0;

  return (
    <GraphErrorBoundary>
      <div className="graph-view">
        <div className="graph-info-banner">
          Page Graph — edges are real wikilinks.{' '}
          <a href="/wiki/PageGraphVsKnowledgeGraph">About the Page Graph</a>
        </div>
        <FilterPanel state={filterState} snapshot={snapshot} onChange={setFilterState} />
        <GraphToolbar
          onFitToView={() => window.cy?.fit()}
          onRefresh={handleRefresh}
          onToggleAnomalies={handleToggleOrphans}
          onToggleEdgeType={handleToggleEdgeType}
          edgeTypes={edgeTypes}
          hiddenEdgeTypes={filterState.hiddenEdgeTypes}
          onlyAnomalies={!filterState.showOrphansStubs}
          timestamp={timestamp}
        />
        <GraphCanvas
          elements={elements}
          selectedId={selectedId}
          focusNodeId={focusNodeId}
          hiddenEdgeTypes={filterState.hiddenEdgeTypes}
          onlyAnomalies={!filterState.showOrphansStubs}
          onNodeClick={handleNodeClick}
          onBackgroundClick={handleBackgroundClick}
          onReady={handleReady}
          onLayoutTimeout={() => console.warn('Layout took too long')}
        />
        {selectedNode && (
          <GraphDetailsDrawer
            selectedNode={selectedNode}
            incidentEdges={incidentEdges}
            onClose={() => setSelectedId(null)}
            onSelectNeighbor={handleNodeClick}
            onOpenPage={handleOpenPage}
          />
        )}
        <div className="graph-bottom-right">
          <GraphZoomSlider layoutDone={layoutDone} />
          <GraphLegend
            hubDegreeThreshold={snapshot?.hubDegreeThreshold || 10}
            timestamp={timestamp}
            clusters={clusterList}
          />
        </div>
        {noVisibleNodes && (
          <div className="graph-empty-overlay">
            No matches —{' '}
            <button type="button" onClick={() => setFilterState(paramsToFilterState(new URLSearchParams()))}>
              clear filters
            </button>
          </div>
        )}
        {!layoutDone && (
          <div className="graph-layout-overlay">Laying out graph...</div>
        )}
      </div>
    </GraphErrorBoundary>
  );
}
