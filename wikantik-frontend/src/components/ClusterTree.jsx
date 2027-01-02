import { useEffect } from 'react';
import { Link } from 'react-router-dom';
import { useClusters, useClusterPages, usePageCluster } from '../queries/pages';
import CollapsibleSection from './CollapsibleSection';
import { isDesignOn, roomForPages } from '../tools/designOn';
import { clusterLabel } from '../utils/clusterLabel';

const byTitle = (a, b) => (a.title || a.slug).localeCompare(b.title || b.slug);

/** The pages of one cluster, fetched when its section is first opened. `room` is the style that keeps their place. */
function ClusterMembers({ cluster, hub, room, activePage, onNavigate }) {
  const query = useClusterPages(cluster);
  useEffect(() => {
    if (query.error) console.warn(`Sidebar: failed to load cluster ${cluster}`, query.error);
  }, [cluster, query.error]);
  // null = loading, false = failed, array = loaded.
  const members = query.isError ? false : (query.isSuccess ? (query.data?.pages || []) : null);

  const link = (p, label) => (
    <Link
      key={p.slug}
      to={`/wiki/${p.slug}`}
      className={`sidebar-link ${activePage === p.slug ? 'active' : ''}`}
      onClick={onNavigate}
      {...(activePage === p.slug ? { 'aria-current': 'page' } : {})}
    >
      {label}
    </Link>
  );

  // The server answers for a cluster with its sub-clusters' pages too; each sub-cluster has its own section.
  const own = Array.isArray(members)
    ? members.filter((p) => p.slug !== hub?.slug && !(p.cluster || '').startsWith(`${cluster}/`)).sort(byTitle)
    : [];
  return (
    <>
      {hub && link(hub, <strong>{hub.title || hub.slug}</strong>)}
      {members === null && <div className="personal-empty" style={room}>Loading…</div>}
      {members === false && <div className="personal-empty">Couldn't load this cluster.</div>}
      {own.map((p) => link(p, p.title || p.slug))}
    </>
  );
}

/**
 * Every cluster the wiki declares, each a collapsed section that loads its pages when opened.
 * Mounted only while "Browse Clusters" is open, so a reader who never opens it costs no request.
 */
export default function ClusterTree({ activePage, onNavigate = () => {} }) {
  const clusterQuery = useClusters();
  const clusters = clusterQuery.isError ? false : (clusterQuery.isSuccess ? (clusterQuery.data?.clusters || []) : null);
  useEffect(() => {
    if (clusterQuery.error) console.warn('Sidebar: failed to load clusters', clusterQuery.error);
  }, [clusterQuery.error]);

  // Which cluster holds the page being read, so its section starts open.
  const pageClusterQuery = usePageCluster(activePage);
  const activeCluster = pageClusterQuery.data ?? null;
  useEffect(() => {
    if (pageClusterQuery.error) console.warn('Sidebar: failed to find the cluster of the current page', pageClusterQuery.error);
  }, [pageClusterQuery.error]);

  const on = isDesignOn();
  // Always in view with the design system on: drawn once, with the page's cluster open, so that nothing in it moves.
  const undecided = on && !!activePage && pageClusterQuery.isPending;
  // What stands below the tree stays out of view until the tree has its height.
  if (clusters === null || undecided) return <div className="personal-empty" style={on ? { minHeight: '100vh' } : undefined}>Loading…</div>;
  if (clusters === false) return <div className="personal-empty">Couldn't load the clusters.</div>;
  if (clusters.length === 0) return <div className="personal-empty">No clusters yet.</div>;

  return clusters
    .slice()
    .sort((a, b) => a.name.localeCompare(b.name))
    .map((c) => {
      const active = c.name === activeCluster;
      return (
        // Remount when the cluster turns out to hold the current page: defaultOpen is read once.
        <CollapsibleSection
          key={`${c.name}:${active}`}
          id={`cluster-${c.name}`}
          title={on ? clusterLabel(c.name.split('/').at(-1)) : c.name}
          className={on && c.name.includes('/') ? 'site-nav-sub' : ''}
          count={c.article_count}
          defaultOpen={active}
        >
          <ClusterMembers cluster={c.name} hub={c.hub_page} room={on ? roomForPages(c.article_count - (c.hub_page ? 1 : 0)) : undefined} activePage={activePage} onNavigate={onNavigate} />
        </CollapsibleSection>
      );
    });
}
