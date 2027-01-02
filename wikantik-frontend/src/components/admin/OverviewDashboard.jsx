// OverviewDashboard.jsx
import { api } from '../../api/client';
import { useAdminResource } from '../../queries/admin';
import PageHeader from './PageHeader';
import MetricCard from './MetricCard';
import { useToolScope } from '../../tools/ToolScope';
import '../../styles/admin.css';

const POLL_MS = 20000; // live cards (load, embeddingActivity) refresh on this cadence

// Each entry: how to render one card from its payload section (`c` is undefined when the
// section is absent or degraded, which the card shows as unavailable). `dim` marks the
// diagnostic band.
function statusCards() {
  return [
    { key: 'health',      label: 'Health',        render: (c) => <MetricCard label="Health" value={c?.status ?? '—'} meta={c?.version} degraded={!c} /> },
    { key: 'load',        label: 'Load',           render: (c) => <MetricCard label="Load" value={c ? `${c.inflight}/${c.permitsMax}` : null} meta={c ? `${c.rejected} shed` : null} degraded={!c} /> },
    { key: 'retrieval',   label: 'Retrieval',      render: (c) => <MetricCard label="Retrieval" value={c?.ndcg5} meta="nDCG@5" to="/admin/retrieval-quality" degraded={!c} /> },
    { key: 'embeddingActivity', label: 'Embedding activity',   render: (c) => <MetricCard label="Embedding activity" value={c?.inFlight} meta={c ? `${c.count}/${c.windowMinutes}m · ${c.errors} err` : null} accent degraded={!c} /> },
    { key: 'searchIndex', label: 'Search & index', render: (c) => <MetricCard label="Search & index" value={c?.indexable} meta={c ? `/${c.total} pages · ${c.embeddingsPct}% of chunks embedded` : null} to="/admin/content" degraded={!c} /> },
    { key: 'users',       label: 'Users',          render: (c) => <MetricCard label="Users" value={c?.users} meta={c ? `${c.apiKeys} keys · ${c.locked} locked` : null} to="/admin/users" degraded={!c} /> },
    { key: 'recent',      label: 'Recent',         render: (c) => <MetricCard label="Recent" degraded={!c}>{c?.items && <ul className="metric-card-feed">{c.items.map((it, i) => <li key={i}>{it}</li>)}</ul>}</MetricCard> },
  ];
}

function metricCards() {
  return [
    { key: 'renderCache',     label: 'Render cache',         render: (c) => <MetricCard dim label="Render cache" value={c?.hits} meta={c ? `${c.misses} miss · ${c.evictions} evict` : null} degraded={!c} /> },
    { key: 'auth',            label: 'Auth activity',        render: (c) => <MetricCard dim label="Auth activity" value={c?.logins} meta={c ? `${c.failed} failed` : null} degraded={!c} /> },
    { key: 'agentSurface',    label: 'Agent surface',        render: (c) => <MetricCard dim label="Agent surface" value={c?.hubSummaryOverlays} meta={c ? `hub overlays · ${c.forAgentBytes}B avg · ${c.hintFailures} hint fails` : null} degraded={!c} /> },
    { key: 'contentQuality',  label: 'Content quality',      render: (c) => <MetricCard dim label="Content quality" value={c?.authoritative} meta={c ? `${c.provisional} prov · ${c.stale} stale · ${c.noVerification} none` : null} degraded={!c} /> },
    { key: 'retrievalModes',  label: 'Retrieval modes',      render: (c) => <MetricCard dim label="Retrieval modes" value={c?.hybrid ?? c?.bm25} meta={c ? `bm25 ${c.bm25 ?? '—'} · hybrid ${c.hybrid ?? '—'} · graph ${c.hybridGraph ?? '—'}` : null} degraded={!c} /> },
    { key: 'attachments',     label: 'Attachments',          render: (c) => <MetricCard dim label="Attachments" value={c?.provider} meta={c ? [c.maxSize, c.allowedCount != null ? `${c.allowedCount} allowed` : null].filter(Boolean).join(' · ') : null} degraded={!c} /> },
  ];
}

export default function OverviewDashboard() {
  // In the design system a section starts with a heading; in the wiki's own look with a line of text.
  const SectionTitle = useToolScope() ? 'h2' : 'div';
  // Polled every POLL_MS; an error replaces the page until the next poll succeeds.
  const { data, error } = useAdminResource(
    ['admin', 'overview'],
    async () => (await api.admin.getOverview()) || {},
    { refetchInterval: POLL_MS },
  );
  if (error !== null) return <div className="error-banner">{error || 'Failed to load overview'}</div>;
  const d = data || {};
  // Honor both degradation signals: a card is degraded if its key is absent OR
  // listed in the server's `degraded` array (even when a partial object came back).
  const cards = { ...d };
  if (Array.isArray(d.degraded)) d.degraded.forEach((k) => { delete cards[k]; });

  return (
    <div className="dashboard page-enter" data-testid="admin-overview">
      <PageHeader title="Overview" description="Everything you administer, at a glance." />
      <SectionTitle className="dashboard-section-title">{SectionTitle === 'h2' ? 'Status' : 'Status & action'}</SectionTitle>
      <div className="dashboard-grid status">
        {statusCards().map(({ key, render }) => (
          <div key={key} data-testid={`metric-card-${key}`}>{render(cards[key])}</div>
        ))}
      </div>
      <SectionTitle className="dashboard-section-title">System metrics</SectionTitle>
      <div className="dashboard-grid metrics">
        {metricCards().map(({ key, render }) => (
          <div key={key} data-testid={`metric-card-${key}`}>{render(cards[key])}</div>
        ))}
      </div>
    </div>
  );
}
